package dev.doublebook.lab;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.Finding;
import dev.doublebook.auditor.MoneyStatus;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.CheckoutService;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.payments.Card;
import dev.doublebook.payments.PaymentSim;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A real core and a real provider, with somebody between them who can lie. The auditor asks the
 * provider itself.
 */
class MoneyJudgeTest {

  private static final Duration SETTLE_GRACE = Duration.ofSeconds(1);
  private static final int PRICE = 5000;

  @TempDir Path drafts;

  private final RealDatabase database = new RealDatabase();
  private PaymentSim provider;
  private Middleman middleman;
  private ConfigurableApplicationContext core;
  private Auditor auditor;

  @BeforeEach
  void openTheSale() throws Exception {
    provider = PaymentSim.temporary();
    middleman = new Middleman(provider.url());
    core = database.startCore(false, provider, middleman.url());
    auditor =
        database.auditor(
            new Auditor.Settings(
                "",
                provider.url().toString(),
                provider.settings().auditKey(),
                SETTLE_GRACE,
                drafts,
                Duration.ofSeconds(10)));
  }

  @AfterEach
  void close() throws Exception {
    Told.asDescribed(auditor);
    core.close();
    middleman.close();
    provider.close();
  }

  /** The auditor looks all the time, while the money of every card is on its way. */
  @Test
  void whateverTheProviderDoesTheHonestCoreIsNotAccused() throws Exception {
    long event = event(60);
    long hurried = event(1);
    Set<Finding> found = new HashSet<>();
    Map<Card, UUID> purchases = new EnumMap<>(Card.class);

    try (ExecutorService buyers = Executors.newVirtualThreadPerTaskExecutor()) {
      Map<Card, Future<UUID>> started = new EnumMap<>(Card.class);
      for (Card card : Card.values()) {
        long sale = card == Card.LATE ? hurried : event;
        started.put(card, buyers.submit(() -> buy(sale, card.ordinal() + 1, card.label())));
      }
      while (started.values().stream().anyMatch(purchase -> !purchase.isDone())) {
        found.addAll(auditor.runOnce());
      }
      for (Card card : Card.values()) {
        purchases.put(card, started.get(card).get());
      }
    }
    while (purchases.values().stream().anyMatch(this::isOpen)) {
      found.addAll(auditor.runOnce());
      Thread.sleep(50);
    }
    found.addAll(settled());

    assertThat(found).isEmpty();
    assertThat(purchases)
        .allSatisfy((card, purchase) ->
            assertThat(status(purchase))
                .isEqualTo(
                    switch (card) {
                      case DECLINED -> "FAILED";
                      case UNDERPAYS -> "REFUNDED";
                      // Nobody else wanted the seat in the meantime.
                      case LATE -> "PAID";
                      default -> "PAID";
                    }));
    assertThat(auditor.status().blind()).isFalse();
    assertThat(auditor.status().money())
        .extracting(
            MoneyStatus::payments,
            MoneyStatus::capturedCents,
            MoneyStatus::refundedCents,
            MoneyStatus::unchecked)
        .containsExactly(9L, 8L * PRICE + PRICE / 2, PRICE / 2L, 0L);
  }

  @Test
  void ticketsForMoneyThatWasNeverTakenAreFound() throws Exception {
    middleman.lie =
        payment -> {
          payment.put("status", "captured");
          payment.put("capturedCents", PRICE);
        };

    UUID purchase = buy(event(60), 1, "declined");

    assertThat(status(purchase)).isEqualTo("PAID");
    assertThat(settled())
        .extracting(Finding::checkId)
        .containsExactlyInAnyOrder(
            "money/ticket-not-paid", "money/status-differs", "money/event-does-not-add-up");
    assertThat(auditor.violations())
        .anySatisfy(v -> assertThat(v.evidence()).contains("\"payments\"", "\"failed\""));
  }

  @Test
  void refundThatNeverHappenedIsFound() throws Exception {
    middleman.keepsRefunds = true;

    UUID purchase = buy(event(60), 1, "underpays");
    while (isOpen(purchase)) {
      Thread.sleep(50);
    }

    assertThat(status(purchase)).isEqualTo("REFUNDED");
    assertThat(settled())
        .extracting(Finding::checkId)
        .containsExactlyInAnyOrder(
            "money/without-ticket", "money/status-differs", "money/event-does-not-add-up");
  }

  @Test
  void moneyThatTheCoreWasNotToldAboutIsFound() throws Exception {
    middleman.lie =
        payment -> {
          payment.put("status", "failed");
          payment.put("capturedCents", 0);
        };

    UUID purchase = buy(event(60), 1, "ok");

    assertThat(status(purchase)).isEqualTo("FAILED");
    assertThat(settled())
        .extracting(Finding::checkId)
        .containsExactlyInAnyOrder(
            "money/without-ticket", "money/status-differs", "money/event-does-not-add-up");
  }

  /** What is found once the time to settle is over. */
  private Set<Finding> settled() throws InterruptedException {
    Set<Finding> found = new HashSet<>(auditor.runOnce());
    Thread.sleep(SETTLE_GRACE.plusMillis(200));
    found.addAll(auditor.runOnce());
    found.addAll(auditor.runOnce());
    return found;
  }

  private long event(int holdSeconds) {
    return core.getBean(Catalog.class)
        .createEvent("money", Catalog.Layout.single(20), holdSeconds, PRICE);
  }

  private UUID buy(long event, int seat, String card) {
    UUID buyer =
        core.getBean(JdbcClient.class)
            .sql("INSERT INTO buyer (id, pseudonym) VALUES (uuidv7(), 'judge') RETURNING id")
            .query(UUID.class)
            .single();
    UUID hold =
        core.getBean(HoldService.class).create(buyer, event, List.of(seat), key()).body().holdId();
    return core.getBean(CheckoutService.class)
        .checkout(buyer, hold, card, key())
        .body()
        .purchaseId();
  }

  private boolean isOpen(UUID purchase) {
    return Set.of("PENDING", "REFUND_PENDING").contains(status(purchase));
  }

  private String status(UUID purchase) {
    return core.getBean(JdbcClient.class)
        .sql("SELECT status FROM purchase WHERE id = :id")
        .param("id", purchase)
        .query(String.class)
        .single();
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
