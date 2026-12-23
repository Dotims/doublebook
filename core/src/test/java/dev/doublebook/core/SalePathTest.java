package dev.doublebook.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.CheckoutService;
import dev.doublebook.core.payment.PurchaseView;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.Outcome;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** The sale rules at the service level, with real concurrency against a real PostgreSQL. */
class SalePathTest extends IntegrationTest {

  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired Catalog catalog;
  @Autowired DataSource dataSource;
  @Autowired TransactionTemplate tx;

  @Test
  void manyBuyersRaceForOneSeatAndExactlyOneWins() throws Exception {
    long event = catalog.createEvent("race", Catalog.Layout.single(4), 60, 5000);
    List<Callable<Optional<HoldView>>> attempts = new ArrayList<>();
    for (int i = 0; i < 64; i++) {
      UUID buyer = newBuyer();
      attempts.add(() -> tryHold(buyer, event, List.of(1)));
    }

    List<HoldView> winners = runTogether(attempts);

    assertThat(winners).hasSize(1);
    PurchaseView purchase =
        checkouts
            .checkout(buyerOf(winners.getFirst()), winners.getFirst().holdId(), "ok", key())
            .body();
    assertThat(purchase.status()).isEqualTo("PAID");
    assertThat(validTickets(event, 1)).isEqualTo(1);
  }

  @Test
  void overlappingHoldsAreAllOrNothing() throws Exception {
    long event = catalog.createEvent("overlap", Catalog.Layout.single(6), 60, 5000);
    List<Callable<Optional<HoldView>>> attempts = new ArrayList<>();
    for (int i = 0; i < 24; i++) {
      UUID buyer = newBuyer();
      List<Integer> seats = i % 2 == 0 ? List.of(1, 2, 3) : List.of(3, 2, 4);
      attempts.add(() -> tryHold(buyer, event, seats));
    }

    List<HoldView> winners = runTogether(attempts);

    assertThat(winners).hasSize(1);
    int held =
        jdbc.sql("SELECT count(*) FROM seat WHERE event_id = :e AND status = 'HELD'")
            .param("e", event)
            .query(Integer.class)
            .single();
    assertThat(held).isEqualTo(3);
  }

  @Test
  void holdLocksItsSeatsInAscendingOrder() throws Exception {
    long event = catalog.createEvent("order", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    // A changed row moves behind its neighbours, so without an index seat 1 is read last.
    jdbc.sql("UPDATE seat SET price_cents = 6000 WHERE event_id = :e AND seat_no = 1")
        .param("e", event)
        .update();

    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        Connection other = dataSource.getConnection();
        Statement lock = other.createStatement()) {
      other.setAutoCommit(false);
      lock.execute("SELECT FROM seat WHERE event_id = " + event + " AND seat_no = 1 FOR UPDATE");
      Future<Outcome<HoldView>> hold =
          pool.submit(() ->
              tx.execute(status -> {
                jdbc.sql("SET LOCAL enable_indexscan = off").update();
                jdbc.sql("SET LOCAL enable_bitmapscan = off").update();
                return holds.create(buyer, event, List.of(3, 2, 1), key());
              }));
      awaitASessionThatWaitsForALock();

      assertThat(seatsWithoutALock(event)).containsExactly(2, 3, 4);

      other.rollback();
      assertThat(hold.get().body().seats()).containsExactly(1, 2, 3);
    }
  }

  @Test
  void sameKeyReturnsTheSameHoldAndADifferentBodyIsRejected() {
    long event = catalog.createEvent("replay", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    String key = key();

    Outcome<HoldView> first = holds.create(buyer, event, List.of(2), key);
    Outcome<HoldView> second = holds.create(buyer, event, List.of(2), key);

    assertThat(first.replayed()).isFalse();
    assertThat(second.replayed()).isTrue();
    assertThat(second.body().holdId()).isEqualTo(first.body().holdId());
    assertThatThrownBy(() -> holds.create(buyer, event, List.of(3), key))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
  }

  @Test
  void anotherBuyerCannotCheckOutOrReleaseTheHold() {
    long event = catalog.createEvent("steal", Catalog.Layout.single(4), 60, 5000);
    UUID owner = newBuyer();
    UUID thief = newBuyer();
    HoldView hold = holds.create(owner, event, List.of(1), key()).body();

    assertThatThrownBy(() -> checkouts.checkout(thief, hold.holdId(), "ok", key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_NOT_FOUND"));
    assertThatThrownBy(() -> holds.release(thief, hold.holdId()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_NOT_FOUND"));
    assertThat(validTickets(event, 1)).isZero();
  }

  @Test
  void secondCheckoutOfTheSameHoldIsRefusedAndIssuesNoSecondTicket() {
    long event = catalog.createEvent("twice", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1), key()).body();
    checkouts.checkout(buyer, hold.holdId(), "ok", key());

    assertThatThrownBy(() -> checkouts.checkout(buyer, hold.holdId(), "ok", key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_CHECKED_OUT"));
    assertThat(validTickets(event, 1)).isEqualTo(1);
  }

  @Test
  void refusedRequestWritesNothing() {
    long event = catalog.createEvent("refused", Catalog.Layout.single(4), 60, 5000);
    holds.create(newBuyer(), event, List.of(1), key());
    UUID loser = newBuyer();

    // Every transaction that writes uses up an id. Autovacuum may take one, hence the 5 tries.
    long fewest =
        LongStream.range(0, 5)
            .map(i -> {
              long before = nextTransactionId();
              assertThat(tryHold(loser, event, List.of(1))).isEmpty();
              return nextTransactionId() - before;
            })
            .min()
            .orElseThrow();

    assertThat(fewest).isZero();
  }

  @Test
  void earlyRefusalNeverReplacesAnotherAnswer() {
    long event = catalog.createEvent("early", Catalog.Layout.single(4), 60, 5000);
    UUID buyer = newBuyer();
    String used = key();
    holds.create(newBuyer(), event, List.of(1), key());
    holds.create(buyer, event, List.of(2), used);

    // Seat 1 is taken each time, and each time something else is the right answer.
    assertThat(refusal(buyer, event, used)).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(refusal(buyer, event, key())).isEqualTo("HOLD_LIMIT");
    assertThat(refusal(UUID.randomUUID(), event, key())).isEqualTo("UNAUTHORIZED");
    assertThat(refusal(newBuyer(), event, "short")).isEqualTo("INVALID_IDEMPOTENCY_KEY");
  }

  @Test
  void eventHasExactlyTheSeatsOfItsLayout() {
    long event = catalog.createEvent("layout", Catalog.Layout.single(30), 60, 5000);

    List<Catalog.SeatInfo> seats = catalog.seats(event);

    assertThat(seats).hasSize(30);
    assertThat(seats.getLast().row()).isEqualTo(2);
    assertThat(seats.getLast().col()).isEqualTo(10);
  }

  @Test
  void expiredHoldIsTakenOverAndItsBuyerCanNoLongerBuy() {
    long event = catalog.createEvent("expiry", Catalog.Layout.single(4), 60, 5000);
    UUID first = newBuyer();
    UUID second = newBuyer();
    HoldView stale = holds.create(first, event, List.of(1), key()).body();
    assertThat(tryHold(second, event, List.of(1))).isEmpty();

    expire(stale);
    HoldView fresh = holds.create(second, event, List.of(1), key()).body();

    assertThatThrownBy(() -> checkouts.checkout(first, stale.holdId(), "ok", key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_LOST"));
    assertThat(checkouts.checkout(second, fresh.holdId(), "ok", key()).body().status())
        .isEqualTo("PAID");
    assertThat(validTickets(event, 1)).isEqualTo(1);
  }

  private void awaitASessionThatWaitsForALock() throws InterruptedException {
    String waiting =
        """
        SELECT count(*) FROM pg_stat_activity
         WHERE datname = current_database() AND wait_event_type = 'Lock'
        """;
    for (int i = 0; i < 500; i++) {
      if (jdbc.sql(waiting).query(Integer.class).single() > 0) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("no session waits for a lock");
  }

  private List<Integer> seatsWithoutALock(long event) {
    return jdbc.sql(
            """
            SELECT seat_no FROM seat WHERE event_id = :e ORDER BY seat_no FOR UPDATE SKIP LOCKED
            """)
        .param("e", event)
        .query(Integer.class)
        .list();
  }

  private Optional<HoldView> tryHold(UUID buyer, long event, List<Integer> seats) {
    try {
      return Optional.of(holds.create(buyer, event, seats, key()).body());
    } catch (ApiException e) {
      assertThat(e.code()).isEqualTo("SEATS_TAKEN");
      return Optional.empty();
    }
  }

  private String refusal(UUID buyer, long event, String key) {
    return catchThrowableOfType(
            ApiException.class, () -> holds.create(buyer, event, List.of(1), key))
        .code();
  }

  private long nextTransactionId() {
    return jdbc.sql("SELECT CAST(CAST(pg_snapshot_xmax(pg_current_snapshot()) AS text) AS bigint)")
        .query(Long.class)
        .single();
  }

  private static <T> List<T> runTogether(List<Callable<Optional<T>>> attempts) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<T> present = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Optional<T>>> futures = new ArrayList<>();
      for (Callable<Optional<T>> attempt : attempts) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return attempt.call();
            }));
      }
      start.countDown();
      for (Future<Optional<T>> future : futures) {
        future.get().ifPresent(present::add);
      }
    }
    return present;
  }

  private UUID buyerOf(HoldView hold) {
    return jdbc.sql("SELECT buyer_id FROM hold WHERE id = :id")
        .param("id", hold.holdId())
        .query(UUID.class)
        .single();
  }

  private int validTickets(long event, int seat) {
    return jdbc.sql(
            "SELECT count(*) FROM ticket WHERE event_id = :e AND seat_no = :s AND status = 'VALID'")
        .param("e", event)
        .param("s", seat)
        .query(Integer.class)
        .single();
  }
}
