package dev.doublebook.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.sale.CheckoutService;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.Outcome;
import dev.doublebook.core.sale.SaleViews.PurchaseView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The sale rules at the service level, with real concurrency against a real PostgreSQL. */
class SalePathTest extends IntegrationTest {

  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired Catalog catalog;
  @Autowired JdbcClient jdbc;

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
        checkouts.checkout(buyerOf(winners.getFirst()), winners.getFirst().holdId(), key()).body();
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

    assertThatThrownBy(() -> checkouts.checkout(thief, hold.holdId(), key()))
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
    checkouts.checkout(buyer, hold.holdId(), key());

    assertThatThrownBy(() -> checkouts.checkout(buyer, hold.holdId(), key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_CHECKED_OUT"));
    assertThat(validTickets(event, 1)).isEqualTo(1);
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
  void expiredHoldIsTakenOverAndItsBuyerCanNoLongerBuy() throws Exception {
    long event = catalog.createEvent("expiry", Catalog.Layout.single(4), 1, 5000);
    UUID first = newBuyer();
    UUID second = newBuyer();
    HoldView stale = holds.create(first, event, List.of(1), key()).body();
    assertThat(tryHold(second, event, List.of(1))).isEmpty();

    Thread.sleep(1200);
    HoldView fresh = holds.create(second, event, List.of(1), key()).body();

    assertThatThrownBy(() -> checkouts.checkout(first, stale.holdId(), key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_LOST"));
    assertThat(checkouts.checkout(second, fresh.holdId(), key()).body().status()).isEqualTo("PAID");
    assertThat(validTickets(event, 1)).isEqualTo(1);
  }

  private Optional<HoldView> tryHold(UUID buyer, long event, List<Integer> seats) {
    try {
      return Optional.of(holds.create(buyer, event, seats, key()).body());
    } catch (ApiException e) {
      assertThat(e.code()).isEqualTo("SEATS_TAKEN");
      return Optional.empty();
    }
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

  private UUID newBuyer() {
    return jdbc.sql("INSERT INTO buyer (id, pseudonym) VALUES (uuidv7(), 'test') RETURNING id")
        .query(UUID.class)
        .single();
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

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
