package dev.doublebook.core.sale;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.sale.SaleViews.HoldView;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The cleanup job ends expired holds and frees only the seats they still own. */
class HoldReaperTest extends IntegrationTest {

  @Autowired HoldReaper reaper;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired Catalog catalog;
  @Autowired JdbcClient jdbc;

  @Test
  void expiredHoldIsEndedAndItsSeatsAreFreed() {
    long event = catalog.createEvent("reap", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1, 2), key()).body();

    reaper.reap();
    assertThat(holdStatus(hold)).isEqualTo("ACTIVE");

    moveDeadlineIntoThePast(hold);
    reaper.reap();

    assertThat(holdStatus(hold)).isEqualTo("EXPIRED");
    assertThat(seatStatuses(event)).containsExactly("FREE", "FREE", "FREE", "FREE");
    assertThat(freedEvents(hold, "EXPIRED")).isEqualTo(2);
    assertThat(holds.create(buyer, event, List.of(1), key()).body().status()).isEqualTo("ACTIVE");
  }

  @Test
  void seatTakenOverByAnotherBuyerIsLeftAlone() {
    long event = catalog.createEvent("reap-takeover", Catalog.Layout.single(4), 60, 5000);
    UUID first = newBuyer();
    UUID second = newBuyer();
    HoldView stale = holds.create(first, event, List.of(1, 2), key()).body();
    moveDeadlineIntoThePast(stale);
    HoldView fresh = holds.create(second, event, List.of(1), key()).body();

    reaper.reap();

    assertThat(holdStatus(stale)).isEqualTo("EXPIRED");
    assertThat(seatStatuses(event)).containsExactly("HELD", "FREE", "FREE", "FREE");
    assertThat(checkouts.checkout(second, fresh.holdId(), key()).body().status()).isEqualTo("PAID");
  }

  @Test
  void checkedOutHoldIsNeverReaped() {
    long event = catalog.createEvent("reap-sold", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(3), key()).body();
    checkouts.checkout(buyer, hold.holdId(), key());
    moveDeadlineIntoThePast(hold);

    reaper.reap();

    assertThat(holdStatus(hold)).isEqualTo("CONVERTED");
    assertThat(seatStatuses(event)).containsExactly("FREE", "FREE", "SOLD", "FREE");
  }

  private void moveDeadlineIntoThePast(HoldView hold) {
    jdbc.sql("UPDATE hold SET expires_at = db_now() - interval '1 second' WHERE id = :id")
        .param("id", hold.holdId())
        .update();
    jdbc.sql("UPDATE seat SET held_until = db_now() - interval '1 second' WHERE hold_id = :id")
        .param("id", hold.holdId())
        .update();
  }

  private String holdStatus(HoldView hold) {
    return jdbc.sql("SELECT status FROM hold WHERE id = :id")
        .param("id", hold.holdId())
        .query(String.class)
        .single();
  }

  private List<String> seatStatuses(long event) {
    return jdbc.sql("SELECT status FROM seat WHERE event_id = :e ORDER BY seat_no")
        .param("e", event)
        .query(String.class)
        .list();
  }

  private int freedEvents(HoldView hold, String reason) {
    return jdbc.sql(
            """
            SELECT count(*) FROM domain_event
             WHERE type = 'SEAT_FREED' AND hold_id = :id AND data->>'reason' = :reason
            """)
        .param("id", hold.holdId())
        .param("reason", reason)
        .query(Integer.class)
        .single();
  }

  private UUID newBuyer() {
    return jdbc.sql("INSERT INTO buyer (id, pseudonym) VALUES (uuidv7(), 'test') RETURNING id")
        .query(UUID.class)
        .single();
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
