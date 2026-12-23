package dev.doublebook.core.sale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.CheckoutService;
import dev.doublebook.core.sale.SaleViews.HoldView;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The cleanup job ends expired holds and frees only the seats they still own. */
class HoldReaperTest extends IntegrationTest {

  @Autowired HoldReaper reaper;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired Catalog catalog;

  @Test
  void expiredHoldIsEndedAndItsSeatsAreFreed() {
    long event = catalog.createEvent("reap", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1, 2), key()).body();

    reaper.reap();
    assertThat(holdStatus(hold)).isEqualTo("ACTIVE");

    expire(hold);
    reaper.reap();

    assertThat(holdStatus(hold)).isEqualTo("EXPIRED");
    assertThat(seatStatuses(event)).containsExactly("FREE", "FREE", "FREE", "FREE");
    assertThat(freedEvents(hold, "EXPIRED")).isEqualTo(2);
  }

  @Test
  void seatsOfAnExpiredHoldGoToOthersFirst() {
    long event = catalog.createEvent("cooldown", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1, 2), key()).body();
    expire(hold);
    reaper.reap();

    assertThatThrownBy(() -> holds.create(buyer, event, List.of(2, 3), key()))
        .isInstanceOfSatisfying(
            ApiException.class,
            e -> {
              assertThat(e.code()).isEqualTo("COOLDOWN");
              assertThat((int) e.details().get("retryAfterSeconds")).isBetween(25, 29);
            });
    assertThat(seatStatuses(event)).containsOnly("FREE");

    HoldView other = holds.create(newBuyer(), event, List.of(2), key()).body();
    assertThat(other.status()).isEqualTo("ACTIVE");
    assertThat(holds.create(buyer, event, List.of(3), key()).body().status()).isEqualTo("ACTIVE");
  }

  @Test
  void holdCannotBeGivenBackAfterItsDeadlineToGetAroundTheCooldown() {
    long event = catalog.createEvent("too-late", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1), key()).body();
    expire(hold);

    assertThatThrownBy(() -> holds.release(buyer, hold.holdId()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_NOT_FOUND"));
    reaper.reap();

    assertThat(holdStatus(hold)).isEqualTo("EXPIRED");
    assertThatThrownBy(() -> holds.create(buyer, event, List.of(1), key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("COOLDOWN"));
  }

  @Test
  void cooldownEnds() {
    long event = catalog.createEvent("cooled", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1), key()).body();
    expire(hold);
    reaper.reap();
    jdbc.sql("UPDATE hold SET expires_at = expires_at - interval '30 seconds' WHERE id = :id")
        .param("id", hold.holdId())
        .update();

    assertThat(holds.create(buyer, event, List.of(1), key()).body().status()).isEqualTo("ACTIVE");
  }

  @Test
  void seatTakenOverByAnotherBuyerIsLeftAlone() {
    long event = catalog.createEvent("reap-takeover", Catalog.Layout.single(4), 60, 5000);
    UUID first = newBuyer();
    UUID second = newBuyer();
    HoldView stale = holds.create(first, event, List.of(1, 2), key()).body();
    expire(stale);
    HoldView fresh = holds.create(second, event, List.of(1), key()).body();

    reaper.reap();

    assertThat(holdStatus(stale)).isEqualTo("EXPIRED");
    assertThat(seatStatuses(event)).containsExactly("HELD", "FREE", "FREE", "FREE");
    assertThat(checkouts.checkout(second, fresh.holdId(), "ok", key()).body().status())
        .isEqualTo("PAID");
  }

  @Test
  void checkedOutHoldIsNeverReaped() {
    long event = catalog.createEvent("reap-sold", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(3), key()).body();
    checkouts.checkout(buyer, hold.holdId(), "ok", key());
    expire(hold);

    reaper.reap();

    assertThat(holdStatus(hold)).isEqualTo("CONVERTED");
    assertThat(seatStatuses(event)).containsExactly("FREE", "FREE", "SOLD", "FREE");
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
}
