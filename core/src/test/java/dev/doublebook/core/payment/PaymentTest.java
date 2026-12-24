package dev.doublebook.core.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.TestProvider;
import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.Payments.Task;
import dev.doublebook.core.payment.PurchaseView.Step;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.SaleViews.HoldView;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** The sale against a payment provider that misbehaves, over HTTP and with real notices. */
class PaymentTest extends IntegrationTest {

  private static final int PRICE = 5000;

  @Autowired Catalog catalog;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired PurchaseQueries purchases;
  @Autowired Payments payments;
  @Autowired ProviderClient provider;
  @Autowired Settlement settlement;
  @Autowired TransactionTemplate tx;

  private record Sale(long event, UUID buyer, HoldView hold, PurchaseView purchase) {}

  @ParameterizedTest
  @CsvSource({
    "ok, PAID, PENDING ANSWER_CAPTURED PAID",
    "slow, PAID, PENDING ANSWER_PROCESSING ANSWER_CAPTURED PAID",
    "repeats, PAID, PENDING ANSWER_CAPTURED PAID",
    "reorders, PAID, PENDING ANSWER_PROCESSING ANSWER_CAPTURED PAID",
    "silent, PAID, PENDING ANSWER_PROCESSING ANSWER_CAPTURED PAID",
    "hangs, PAID, PENDING NO_ANSWER ANSWER_CAPTURED PAID",
    "errors, PAID, PENDING ANSWER_ERROR ANSWER_CAPTURED PAID",
    "declined, FAILED, PENDING ANSWER_FAILED DECLINED",
    "underpays, REFUNDED, PENDING ANSWER_CAPTURED REFUND_PENDING ANSWER_REFUNDED REFUNDED",
    "unknown, FAILED, PENDING ANSWER_REFUSED DECLINED",
  })
  void moneyAndTicketsAgreeWhateverTheProviderDoes(String card, String end, String story)
      throws Exception {
    Sale sale = buy(card, 60);

    PurchaseView purchase = await(sale, end);

    assertThat(purchase.history())
        .extracting(Step::what)
        .filteredOn(what -> !what.startsWith("NOTICE"))
        .containsExactlyInAnyOrder(story.split(" "));
    assertThat(purchase.tickets()).hasSize(end.equals("PAID") ? 2 : 0);
    assertThat(seats(sale.event())).containsOnly(end.equals("PAID") ? "SOLD" : "FREE");
    assertThat(hold(sale.hold().holdId()).status())
        .isEqualTo(end.equals("PAID") ? "CONVERTED" : "RELEASED");
    assertThat(kept(purchase)).isEqualTo(end.equals("PAID") ? 2 * PRICE : 0);
  }

  @Test
  void moneyThatComesAfterTheEndOfTheHoldIsGivenBack() throws Exception {
    Sale late = buy("late", 1);
    UUID other = newBuyer();
    Thread.sleep(Duration.between(Instant.now(), deadline(late).toInstant()).plusMillis(100));
    HoldView taken = holds.create(other, late.event(), List.of(1), key()).body();
    PurchaseView second = checkouts.checkout(other, taken.holdId(), "ok", key()).body();
    assertThat(second.status()).isEqualTo("PAID");

    PurchaseView purchase = await(late, "REFUNDED");

    assertThat(purchase.tickets()).isEmpty();
    assertThat(kept(purchase)).isZero();
    assertThat(kept(second)).isEqualTo(PRICE);
    assertThat(seats(late.event())).containsExactly("SOLD", "FREE");
  }

  @Test
  void paymentThatIsStillOpenAtTheEndOfTheHoldIsCanceled() throws Exception {
    Sale sale = begun("slow");
    expire(sale.hold());
    provider.create(sale.purchase().purchaseId(), sale.event(), 2 * PRICE, "slow", deadline(sale));

    leaseEnds(sale);

    PurchaseView purchase = await(sale, "FAILED");
    assertThat(TestProvider.ledgerOf(purchase.purchaseId()))
        .extracting(entry -> entry.path("type").asString())
        .containsExactly("created", "canceled");
    assertThat(seats(sale.event())).containsOnly("FREE");
    assertThatThrownBy(() -> holds.create(sale.buyer(), sale.event(), List.of(1), key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("COOLDOWN"));
  }

  @Test
  void moneyIsFoundAgainAfterACrashBetweenTheProviderAndTheDatabase() throws Exception {
    Sale sale = begun("ok");
    // The provider has taken the money, and then this process died.
    provider.create(sale.purchase().purchaseId(), sale.event(), 2 * PRICE, "ok", deadline(sale));
    assertThat(sale.purchase().status()).isEqualTo("PENDING");

    leaseEnds(sale);

    PurchaseView purchase = await(sale, "PAID");
    assertThat(purchase.tickets()).hasSize(2);
    assertThat(kept(purchase)).isEqualTo(2 * PRICE);
  }

  @Test
  void purchaseWhoseRequestNeverArrivedFailsAfterTheHold() throws Exception {
    Sale sale = begun("ok");
    expire(sale.hold());

    leaseEnds(sale);

    PurchaseView purchase = await(sale, "FAILED");
    assertThat(purchase.history())
        .extracting(Step::what)
        .containsExactly("PENDING", "ANSWER_UNKNOWN", "CANCELED");
    assertThat(TestProvider.ledgerOf(purchase.purchaseId())).isEmpty();
    assertThat(seats(sale.event())).containsOnly("FREE");
    // A request may still be on its way, so nobody gives up in the first 2 seconds.
    assertThat(Duration.between(deadline(sale), purchase.history().getLast().at()))
        .isGreaterThanOrEqualTo(Duration.ofSeconds(2));
  }

  @Test
  void manyWorkersSettleOnePaymentOnce() throws Exception {
    Sale sale = begun("ok");
    UUID id = sale.purchase().purchaseId();
    Task task = payments.take(id).orElseThrow();
    Facts paid = new Facts("pay_test", Facts.State.CAPTURED, 2 * PRICE, 0, "EUR");

    List<Future<?>> all = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 20; i++) {
        all.add(pool.submit(() -> settlement.apply(task, paid, Duration.ofHours(1))));
      }
    }

    for (Future<?> one : all) {
      one.get();
    }
    PurchaseView purchase = purchases.purchase(id, sale.buyer()).orElseThrow();
    assertThat(purchase.status()).isEqualTo("PAID");
    assertThat(purchase.tickets()).hasSize(2);
    assertThat(purchase.history())
        .extracting(Step::what, Step::cents, Step::times)
        .containsExactly(
            tuple("PENDING", 2 * PRICE, 1),
            tuple("ANSWER_CAPTURED", 2 * PRICE, 20),
            tuple("PAID", 2 * PRICE, 1));
  }

  @Test
  void answersAndNoticesSayHowMuchMoneyMoved() throws Exception {
    Sale sale = buy("underpays", 60);

    PurchaseView purchase = await(sale, "REFUNDED");
    Instant end = Instant.now().plusSeconds(30);
    while (notices(purchase, "NOTICE_REFUNDED") < 1) {
      assertThat(Instant.now()).isBefore(end);
      Thread.sleep(20);
      purchase = purchases.purchase(purchase.purchaseId(), sale.buyer()).orElseThrow();
    }

    assertThat(purchase.history())
        .extracting(Step::what, Step::cents)
        .contains(
            tuple("PENDING", 2 * PRICE),
            tuple("ANSWER_CAPTURED", PRICE),
            tuple("NOTICE_CAPTURED", PRICE),
            tuple("ANSWER_REFUNDED", PRICE),
            tuple("NOTICE_REFUNDED", PRICE));
  }

  @Test
  void historySaysWhichRequestWasAnswered() throws Exception {
    PurchaseView purchase = await(buy("errors", 60), "PAID");

    assertThat(purchase.history())
        .extracting(Step::what, Step::request)
        .contains(
            tuple("PENDING", null),
            tuple("ANSWER_ERROR", 1),
            tuple("ANSWER_CAPTURED", 2),
            tuple("PAID", null));
  }

  @Test
  void resultDependsOnTheFactsAndNotOnTheirOrder() {
    Facts open = new Facts("pay_test", Facts.State.PROCESSING, 0, 0, "EUR");
    Facts paid = new Facts("pay_test", Facts.State.CAPTURED, 2 * PRICE, 0, "EUR");
    Facts half = new Facts("pay_test", Facts.State.CAPTURED, PRICE, 0, "EUR");
    Facts halfBack = new Facts("pay_test", Facts.State.CAPTURED, PRICE, PRICE, "EUR");
    Facts declined = new Facts("pay_test", Facts.State.FAILED, 0, 0, "EUR");
    Facts otherMoney = new Facts("pay_test", Facts.State.CAPTURED, 2 * PRICE, 0, "USD");
    Facts allBack = new Facts("pay_test", Facts.State.CAPTURED, 2 * PRICE, 2 * PRICE, "EUR");

    for (List<Facts> order : orders(List.of(open, paid, open))) {
      assertThat(endAfter(order)).as("%s", order).isEqualTo("PAID with 2 tickets");
    }
    for (List<Facts> order : orders(List.of(open, half, halfBack))) {
      assertThat(endAfter(order)).as("%s", order).isEqualTo("REFUNDED with 0 tickets");
    }
    for (List<Facts> order : orders(List.of(open, declined, open))) {
      assertThat(endAfter(order)).as("%s", order).isEqualTo("FAILED with 0 tickets");
    }
    assertThat(endAfter(List.of(otherMoney))).isEqualTo("REFUND_PENDING with 0 tickets");
    assertThat(endAfter(List.of(allBack))).isEqualTo("REFUNDED with 0 tickets");
  }

  @Test
  void moneyTakenForAPurchaseThatWasGivenUpIsGivenBack() throws Exception {
    Sale sale = begun("ok");
    UUID id = sale.purchase().purchaseId();
    expire(sale.hold());
    leaseEnds(sale);
    await(sale, "FAILED");

    // The request was on its way all the time. The provider takes the money and says so.
    provider.create(id, sale.event(), 2 * PRICE, "ok", deadline(sale));

    PurchaseView purchase = await(sale, "REFUNDED");
    assertThat(kept(purchase)).isZero();
    assertThat(purchase.tickets()).isEmpty();
  }

  @Test
  void refundWhoseAnswerWasLostIsNotSentTwice() throws Exception {
    Sale sale = begun("errors");
    UUID id = sale.purchase().purchaseId();
    assertThatThrownBy(() -> provider.create(id, sale.event(), 2 * PRICE, "errors", deadline(sale)))
        .isInstanceOf(ProviderClient.NoAnswer.class);
    String payment = provider.find(id).orElseThrow().id();

    // The money has gone back, but the answer to this request is an error.
    assertThatThrownBy(() -> provider.refund(payment, id, 0, PRICE))
        .isInstanceOf(ProviderClient.NoAnswer.class);

    assertThat(provider.refund(payment, id, 0, PRICE).refundedCents()).isEqualTo(PRICE);
  }

  @Test
  void checkoutExtendsTheHoldOnce() {
    long event = catalog.createEvent("extend", Catalog.Layout.single(2), 60, PRICE);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1), key()).body();

    checkouts.checkout(buyer, hold.holdId(), "slow", key());

    HoldView extended = hold(hold.holdId());
    // 60 seconds to choose and 90 to pay, counted from the start of the hold.
    assertThat(Duration.between(hold.expiresAt(), extended.expiresAt()))
        .isEqualTo(Duration.ofSeconds(90));
    assertThatThrownBy(() -> checkouts.checkout(buyer, hold.holdId(), "slow", key()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_CHECKED_OUT"));
    assertThat(hold(hold.holdId()).expiresAt()).isEqualTo(extended.expiresAt());
  }

  @Test
  void extensionStopsAtTheLongestLifeOfAHold() {
    long event = catalog.createEvent("extend", Catalog.Layout.single(2), 60, PRICE);
    jdbc.sql("UPDATE event SET max_ttl_s = 100 WHERE id = :id").param("id", event).update();
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1), key()).body();

    checkouts.begin(buyer, hold.holdId(), "ok", key());

    assertThat(Duration.between(hold.expiresAt(), hold(hold.holdId()).expiresAt()))
        .isEqualTo(Duration.ofSeconds(40));
    assertThat(
            jdbc.sql("SELECT held_until FROM seat WHERE hold_id = :id")
                .param("id", hold.holdId())
                .query(OffsetDateTime.class)
                .single())
        .isEqualTo(hold(hold.holdId()).expiresAt());
  }

  @Test
  void noticeThatArrivesDuringATryIsNotPostponed() {
    Sale sale = begun("ok");
    UUID id = sale.purchase().purchaseId();
    Task task = payments.take(id).orElseThrow();
    payments.tryAgain(task, Duration.ofSeconds(20));
    assertThat(secondsToTheNextTry(id)).isBetween(15.0, 20.0);

    // Its own transaction, so the driver of this test sees nothing before the rollback.
    tx.executeWithoutResult(status -> {
      payments.wake(id, false);
      payments.tryAgain(task, Duration.ofSeconds(20));
      assertThat(secondsToTheNextTry(id)).isLessThanOrEqualTo(0);
      payments.finish(task);
      assertThat(secondsToTheNextTry(id)).isLessThanOrEqualTo(0);
      status.setRollbackOnly();
    });
  }

  @Test
  void workerThatCameLaterHasTheLastWord() {
    Sale sale = begun("ok");
    UUID id = sale.purchase().purchaseId();
    Task slow = payments.take(id).orElseThrow();
    Task next = payments.take(id).orElseThrow();
    payments.tryAgain(next, Duration.ofSeconds(20));

    payments.tryAgain(slow, Duration.ofSeconds(100));
    payments.finish(slow);

    assertThat(secondsToTheNextTry(id)).isBetween(15.0, 20.0);
    payments.finish(next);
  }

  @Test
  void nextTryIsNotLaterThanTheEndOfTheHold() {
    Sale sale = begun("ok");
    Task task = payments.take(sale.purchase().purchaseId()).orElseThrow();
    jdbc.sql("UPDATE hold SET expires_at = db_now() + interval '15 seconds' WHERE id = :id")
        .param("id", sale.hold().holdId())
        .update();

    payments.tryAgain(task, Duration.ofSeconds(100));

    assertThat(secondsToTheNextTry(task.purchaseId())).isBetween(10.0, 15.0);
    payments.finish(task);
  }

  @Test
  void duePaymentIsTakenByOneWorker() throws Exception {
    List<UUID> due = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      due.add(begun("ok").purchase().purchaseId());
    }
    // Uncommitted, so only the 2 workers below can see that these payments are due.
    List<UUID> taken = new ArrayList<>();
    tx.executeWithoutResult(status -> {
      jdbc.sql("UPDATE payment SET next_try_at = db_now() WHERE purchase_id IN (:ids)")
          .param("ids", due)
          .update();
      payments.takeDue(6).forEach(task -> taken.add(task.purchaseId()));
      assertThat(taken).hasSize(6);
      payments.takeDue(100).forEach(task -> taken.add(task.purchaseId()));
      status.setRollbackOnly();
    });

    assertThat(taken).containsExactlyInAnyOrderElementsOf(due);
  }

  @Test
  void holdCannotBeGivenBackWhileItsPaymentIsOnItsWay() {
    Sale sale = begun("ok");

    assertThatThrownBy(() -> holds.release(sale.buyer(), sale.hold().holdId()))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("HOLD_CHECKED_OUT"));
    assertThat(seats(sale.event())).containsOnly("HELD");
  }

  @Test
  void declinedBuyerCanTryAgainAtOnce() throws Exception {
    Sale sale = buy("declined", 60);
    await(sale, "FAILED");

    HoldView again = holds.create(sale.buyer(), sale.event(), List.of(1, 2), key()).body();

    assertThat(checkouts.checkout(sale.buyer(), again.holdId(), "ok", key()).body().status())
        .isEqualTo("PAID");
  }

  @Test
  void sameKeyReturnsTheSamePurchaseInItsPresentState() throws Exception {
    long event = catalog.createEvent("replay", Catalog.Layout.single(2), 60, PRICE);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1), key()).body();
    String key = key();
    PurchaseView first = checkouts.checkout(buyer, hold.holdId(), "slow", key).body();
    await(new Sale(event, buyer, hold, first), "PAID");

    PurchaseView again = checkouts.checkout(buyer, hold.holdId(), "slow", key).body();

    assertThat(first.status()).isEqualTo("PENDING");
    assertThat(again.purchaseId()).isEqualTo(first.purchaseId());
    assertThat(again.status()).isEqualTo("PAID");
    assertThatThrownBy(() -> checkouts.checkout(buyer, hold.holdId(), "ok", key))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
  }

  @Test
  void repeatedNoticesAreCountedAndChangeNothing() throws Exception {
    Sale sale = buy("repeats", 60);

    Instant end = Instant.now().plusSeconds(30);
    PurchaseView purchase = sale.purchase();
    while (notices(purchase, "NOTICE_CAPTURED") < 5) {
      assertThat(Instant.now()).isBefore(end);
      Thread.sleep(20);
      purchase = purchases.purchase(purchase.purchaseId(), sale.buyer()).orElseThrow();
    }

    assertThat(purchase.history()).filteredOn(s -> s.what().startsWith("NOTICE")).hasSize(1);
    assertThat(purchase.tickets()).hasSize(2);
    assertThat(TestProvider.ledgerOf(purchase.purchaseId())).hasSize(2);
  }

  private static int notices(PurchaseView purchase, String what) {
    return purchase.history().stream()
        .filter(step -> step.what().equals(what))
        .mapToInt(Step::times)
        .sum();
  }

  /** Two seats, held and checked out. */
  private Sale buy(String card, int holdSeconds) {
    long event = catalog.createEvent(card, Catalog.Layout.single(2), holdSeconds, PRICE);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1, 2), key()).body();
    return new Sale(
        event, buyer, hold, checkouts.checkout(buyer, hold.holdId(), card, key()).body());
  }

  /** The first transaction of a checkout has committed, and nobody has asked for the money yet. */
  private Sale begun(String card) {
    long event = catalog.createEvent("begun", Catalog.Layout.single(2), 60, PRICE);
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1, 2), key()).body();
    UUID purchase = checkouts.begin(buyer, hold.holdId(), card, key()).body();
    return new Sale(event, buyer, hold, purchases.purchase(purchase, buyer).orElseThrow());
  }

  private double secondsToTheNextTry(UUID purchase) {
    return jdbc.sql(
            """
            SELECT CAST(extract(epoch FROM next_try_at - db_now()) AS float8)
              FROM payment WHERE purchase_id = :id
            """)
        .param("id", purchase)
        .query(Double.class)
        .single();
  }

  private void leaseEnds(Sale sale) {
    jdbc.sql("UPDATE payment SET next_try_at = db_now() WHERE purchase_id = :id")
        .param("id", sale.purchase().purchaseId())
        .update();
  }

  private PurchaseView await(Sale sale, String status) throws InterruptedException {
    Instant end = Instant.now().plusSeconds(30);
    while (true) {
      PurchaseView purchase =
          purchases.purchase(sale.purchase().purchaseId(), sale.buyer()).orElseThrow();
      if (purchase.status().equals(status)) {
        return purchase;
      }
      assertThat(Instant.now()).as("%s becomes %s", purchase, status).isBefore(end);
      Thread.sleep(20);
    }
  }

  private String endAfter(List<Facts> facts) {
    Sale sale = begun("ok");
    UUID id = sale.purchase().purchaseId();
    Task task = payments.take(id).orElseThrow();
    facts.forEach(fact -> settlement.apply(task, fact, Duration.ofHours(1)));
    PurchaseView purchase = purchases.purchase(id, sale.buyer()).orElseThrow();
    payments.finish(task);
    return purchase.status() + " with " + purchase.tickets().size() + " tickets";
  }

  private static List<List<Facts>> orders(List<Facts> facts) {
    if (facts.isEmpty()) {
      return List.of(List.of());
    }
    List<List<Facts>> all = new ArrayList<>();
    for (int i = 0; i < facts.size(); i++) {
      List<Facts> rest = new ArrayList<>(facts);
      Facts first = rest.remove(i);
      orders(rest)
          .forEach(order -> all.add(Stream.concat(Stream.of(first), order.stream()).toList()));
    }
    return all;
  }

  /** What the provider has taken and not given back, from its own ledger. */
  private static int kept(PurchaseView purchase) throws Exception {
    int kept = 0;
    for (JsonNode entry : TestProvider.ledgerOf(purchase.purchaseId())) {
      kept +=
          switch (entry.path("type").asString()) {
            case "captured" -> entry.path("amountCents").asInt();
            case "refunded" -> -entry.path("amountCents").asInt();
            default -> 0;
          };
    }
    return kept;
  }

  private List<String> seats(long event) {
    return jdbc.sql("SELECT status FROM seat WHERE event_id = :e ORDER BY seat_no")
        .param("e", event)
        .query(String.class)
        .list();
  }

  private HoldView hold(UUID id) {
    return jdbc.sql(
            """
            SELECT id AS hold_id, event_id, seat_nos AS seats, status, expires_at,
                   db_now() AS server_time
              FROM hold WHERE id = :id
            """)
        .param("id", id)
        .query((rs, n) ->
            new HoldView(
                id,
                rs.getLong("event_id"),
                List.of((Integer[]) rs.getArray("seats").getArray()),
                rs.getString("status"),
                rs.getObject("expires_at", OffsetDateTime.class),
                rs.getObject("server_time", OffsetDateTime.class),
                null))
        .single();
  }

  private OffsetDateTime deadline(Sale sale) {
    return hold(sale.hold().holdId()).expiresAt();
  }
}
