package dev.doublebook.core.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.payment.CheckoutService;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.SaleViews.HoldView;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

/** A sale closes, is deleted as a whole a little later, and the next one opens. */
class EventPurgeTest extends IntegrationTest {

  /** The last hold of these events can end 60 + 90 seconds after closing. */
  private static final int LAST_HOLD_SECONDS = 150;

  @Autowired EventPurge purge;
  @Autowired DemoSale demoSale;
  @Autowired Catalog catalog;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;

  @Test
  void oldEventIsDeletedWithEverythingThatBelongsToIt() {
    long old = soldAndHeldEvent();
    long current = soldAndHeldEvent();
    List<Integer> before = rowsOf(current);
    closedFor(old, LAST_HOLD_SECONDS + 61);

    purge.purge();

    assertThat(rowsOf(old)).containsOnly(0);
    assertThat(rowsOf(current)).isEqualTo(before).doesNotContain(0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"PENDING", "REFUND_PENDING"})
  void eventIsKeptAsLongAsMoneyIsOnItsWay(String status) {
    long event = soldAndHeldEvent();
    closedFor(event, LAST_HOLD_SECONDS + 61);
    jdbc.sql("UPDATE purchase SET status = :status WHERE event_id = :id")
        .param("status", status)
        .param("id", event)
        .update();

    purge.purge();
    assertThat(rowsOf(event)).doesNotContain(0);

    jdbc.sql("UPDATE purchase SET status = 'REFUNDED' WHERE event_id = :id")
        .param("id", event)
        .update();
    purge.purge();
    assertThat(rowsOf(event)).containsOnly(0);
  }

  @Test
  void eventIsKeptAsLongAsAHoldCouldStillBeAlive() {
    long event = soldAndHeldEvent();
    List<Integer> before = rowsOf(event);
    closedFor(event, LAST_HOLD_SECONDS);

    purge.purge();

    assertThat(rowsOf(event)).isEqualTo(before);
  }

  @Test
  void closedSaleTakesNoNewHoldsAndFinishesTheOldOnes() {
    long event = catalog.createEvent("closing", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    String key = key();
    HoldView hold = holds.create(buyer, event, List.of(1), key).body();
    closedFor(event, 0);

    assertThatThrownBy(() -> holds.create(newBuyer(), event, List.of(2), key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("SALE_CLOSED"));
    assertThat(holds.create(buyer, event, List.of(1), key).replayed()).isTrue();
    assertThat(checkouts.checkout(buyer, hold.holdId(), "ok", key()).body().status())
        .isEqualTo("PAID");
  }

  @Test
  void buyerIsDeletedOnceTheTokenHasExpiredAndNothingIsLeft() {
    UUID idle = newBuyer();
    UUID owner = newBuyer();
    UUID recent = newBuyer();
    long event = catalog.createEvent("owned", Catalog.Layout.single(4), 60, 5000);
    holds.create(owner, event, List.of(1), key());
    jdbc.sql(
            """
            INSERT INTO idempotency (buyer_id, key, operation, request_hash)
            VALUES (:id, 'left behind', 'HOLD', '')
            """)
        .param("id", idle)
        .update();
    jdbc.sql(
            """
            UPDATE buyer SET created_at = created_at - interval '12 hours 61 seconds'
             WHERE id IN (:ids)
            """)
        .param("ids", List.of(idle, owner))
        .update();

    purge.purge();

    assertThat(count("buyer WHERE id", idle)).isZero();
    assertThat(count("idempotency WHERE buyer_id", idle)).isZero();
    assertThat(count("buyer WHERE id", owner)).isOne();
    assertThat(count("buyer WHERE id", recent)).isOne();
  }

  @Test
  void nextSaleOpensWhenTheLastOneHasClosed() {
    jdbc.sql("UPDATE event SET closes_at = db_now() WHERE NOT arena").update();
    assertThat(catalog.hasOpenSale()).isFalse();
    int sales = catalog.events().size();

    demoSale.openIfNoneIsOpen();
    demoSale.openIfNoneIsOpen();

    assertThat(catalog.hasOpenSale()).isTrue();
    assertThat(catalog.events()).hasSize(sales + 1);
    assertThat(catalog.events().getFirst().name()).isEqualTo("The Quiet Engines");
  }

  /** Has at least 1 row in every table that belongs to an event. */
  private long soldAndHeldEvent() {
    long event = catalog.createEvent("purge", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView sold = holds.create(buyer, event, List.of(1, 2), key()).body();
    checkouts.checkout(buyer, sold.holdId(), "ok", key());
    holds.create(newBuyer(), event, List.of(3), key());
    return event;
  }

  private void closedFor(long event, int seconds) {
    jdbc.sql(
            """
            UPDATE event SET closes_at = db_now() - make_interval(secs => :seconds) WHERE id = :id
            """)
        .param("seconds", seconds)
        .param("id", event)
        .update();
  }

  private List<Integer> rowsOf(long event) {
    return Stream.of(
            "event WHERE id",
            "seat WHERE event_id",
            "hold WHERE event_id",
            "purchase WHERE event_id",
            "ticket WHERE event_id",
            "domain_event WHERE event_id")
        .map(table -> count(table, event))
        .toList();
  }

  private int count(String tableAndColumn, Object id) {
    return jdbc.sql("SELECT count(*) FROM " + tableAndColumn + " = :id")
        .param("id", id)
        .query(Integer.class)
        .single();
  }
}
