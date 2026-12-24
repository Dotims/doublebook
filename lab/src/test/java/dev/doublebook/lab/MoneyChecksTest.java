package dev.doublebook.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.Finding;
import dev.doublebook.auditor.MoneyStatus;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Tickets in the real schema against a ledger that the test writes. Seats 1 and 2 are sold for 100
 * each in one purchase, seat 3 was paid for and given back, and nobody paid for seat 4.
 */
class MoneyChecksTest {

  private static final Duration SETTLE_GRACE = Duration.ofSeconds(1);
  private static final Duration GAP_GRACE = Duration.ofMillis(1500);
  private static final long EVENT = 1;
  private static final UUID SOLD = id("d", 1);
  private static final UUID REFUNDED = id("d", 3);
  private static final UUID DECLINED = id("d", 4);

  private static final List<String> SALE =
      List.of(
          """
          INSERT INTO event (name, seat_count, hold_ttl_s, pay_ttl_s, max_ttl_s, cool_ttl_s,
                             closes_at)
          VALUES ('Money', 4, 60, 90, 150, 30, now() + interval '1 day')
          """,
          """
          INSERT INTO buyer (id, pseudonym)
          SELECT CAST('b0000000-0000-0000-0000-00000000000' || n AS uuid), 'buyer ' || n
            FROM generate_series(1, 4) n
          """,
          """
          INSERT INTO hold (id, event_id, buyer_id, seat_nos, status, created_at, expires_at,
                            extended, ended_at)
          SELECT CAST('a0000000-0000-0000-0000-00000000000' || n AS uuid), 1,
                 CAST('b0000000-0000-0000-0000-00000000000' || n AS uuid), seats, status, now(),
                 now() + interval '60 seconds', true, now()
            FROM (VALUES (1, '{1,2}'::int[], 'CONVERTED'), (3, '{3}', 'RELEASED'),
                         (4, '{4}', 'RELEASED')) AS h(n, seats, status)
          """,
          """
          INSERT INTO purchase (id, hold_id, buyer_id, event_id, amount_cents, status)
          SELECT CAST('d0000000-0000-0000-0000-00000000000' || n AS uuid),
                 CAST('a0000000-0000-0000-0000-00000000000' || n AS uuid),
                 CAST('b0000000-0000-0000-0000-00000000000' || n AS uuid), 1, cents, status
            FROM (VALUES (1, 200, 'PAID'), (3, 100, 'REFUNDED'), (4, 100, 'FAILED'))
                   AS p(n, cents, status)
          """,
          """
          INSERT INTO seat (event_id, seat_no, section, row_no, col_no, price_cents, status,
                            ticket_id)
          SELECT 1, n, 'A', 1, n, 100, CASE WHEN n < 3 THEN 'SOLD' ELSE 'FREE' END,
                 CASE WHEN n < 3 THEN CAST('c0000000-0000-0000-0000-00000000000' || n AS uuid) END
            FROM generate_series(1, 4) n
          """,
          """
          INSERT INTO ticket (id, event_id, seat_no, buyer_id, purchase_id, status, issued_at)
          SELECT CAST('c0000000-0000-0000-0000-00000000000' || n AS uuid), 1, n,
                 'b0000000-0000-0000-0000-000000000001', 'd0000000-0000-0000-0000-000000000001',
                 'VALID', now()
            FROM generate_series(1, 2) n
          """);

  private interface Act {
    void on(MoneyChecksTest sale) throws Exception;
  }

  record Break(String name, Set<String> caughtBy, Act act) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<Break> breaks() {
    return Stream.of(
        new Break(
            "tickets for a payment that was declined",
            Set.of("money/ticket-not-paid", "money/status-differs", "money/event-does-not-add-up"),
            sale -> {
              sale.sql("UPDATE ticket SET purchase_id = :id", DECLINED);
              sale.sql("UPDATE purchase SET status = 'PAID' WHERE id = :id", DECLINED);
              sale.provider.write("refunded", SOLD, EVENT, 200);
              sale.sql("UPDATE purchase SET status = 'REFUNDED' WHERE id = :id", SOLD);
            }),
        new Break(
            "tickets for half of their price",
            Set.of("money/ticket-not-paid", "money/event-does-not-add-up"),
            sale -> sale.sql("UPDATE seat SET price_cents = 200 WHERE event_id = 1", null)),
        new Break(
            "tickets paid with other money",
            Set.of("money/ticket-not-paid", "money/event-does-not-add-up"),
            sale -> sale.sql("UPDATE audit.provider_payment SET currency = 'USD'", null)),
        new Break(
            "a refund and tickets",
            Set.of("money/ticket-not-paid", "money/status-differs", "money/event-does-not-add-up"),
            sale -> sale.provider.write("refunded", SOLD, EVENT, 200)),
        new Break(
            "money and no tickets",
            Set.of("money/without-ticket", "money/event-does-not-add-up"),
            sale -> sale.sql("UPDATE ticket SET status = 'VOID' WHERE purchase_id = :id", SOLD)),
        new Break(
            "money for a purchase that the database lost",
            Set.of("money/without-ticket", "money/event-does-not-add-up"),
            sale -> {
              sale.provider.write("created", UUID.randomUUID(), EVENT, 100);
              sale.provider.write("captured", UUID.randomUUID(), EVENT, 100);
            }),
        new Break(
            "money taken twice",
            Set.of("money/without-ticket", "money/event-does-not-add-up"),
            sale -> sale.provider.write("captured", SOLD, EVENT, 200)),
        new Break(
            "a purchase that failed and was charged",
            Set.of("money/without-ticket", "money/status-differs", "money/event-does-not-add-up"),
            sale -> sale.provider.write("captured", DECLINED, EVENT, 100)),
        new Break(
            "a refund that only the sale knows about",
            Set.of("money/without-ticket", "money/status-differs", "money/event-does-not-add-up"),
            sale -> {
              sale.provider.write("captured", DECLINED, EVENT, 100);
              sale.sql("UPDATE purchase SET status = 'REFUNDED' WHERE id = :id", DECLINED);
            }),
        new Break(
            "a refund that was sent twice",
            Set.of("money/refunded-too-much", "money/event-does-not-add-up"),
            sale -> sale.provider.write("refunded", REFUNDED, EVENT, 100)));
  }

  @TempDir Path drafts;

  private final RealDatabase database = new RealDatabase();
  private final StubProvider provider = new StubProvider();
  private JdbcClient core;
  private Auditor auditor;

  MoneyChecksTest() throws IOException {}

  @BeforeEach
  void openTheBooks() {
    database.migrateCore();
    core = database.asCore();
    SALE.forEach(statement -> core.sql(statement).update());
    for (UUID purchase : List.of(SOLD, REFUNDED, DECLINED)) {
      int cents = purchase.equals(SOLD) ? 200 : 100;
      provider.write("created", purchase, EVENT, cents);
      provider.write(purchase.equals(DECLINED) ? "failed" : "captured", purchase, EVENT, cents);
    }
    provider.write("refunded", REFUNDED, EVENT, 100);
    auditor = auditor();
  }

  @AfterEach
  void close() {
    provider.close();
  }

  @Test
  void booksThatAgreeHaveNoFindings() throws Exception {
    assertThat(findings()).isEmpty();
    assertThat(auditor.status().blind()).isFalse();
    assertThat(auditor.status().money())
        .extracting(
            MoneyStatus::payments,
            MoneyStatus::capturedCents,
            MoneyStatus::refundedCents,
            MoneyStatus::unchecked)
        .containsExactly(2L, 300L, 100L, 0L);
  }

  @ParameterizedTest
  @MethodSource("breaks")
  void breakIsCaughtByTheRightChecks(Break broken) throws Exception {
    auditor.runOnce();
    broken.act().on(this);

    assertThat(findings()).containsExactlyInAnyOrderElementsOf(broken.caughtBy());
    assertThat(findings()).as("counted once").isEmpty();
  }

  @Test
  void everyCheckOfTheMoneyHasABreakThatTriggersIt() {
    Set<String> covered = breaks().flatMap(b -> b.caughtBy().stream()).collect(Collectors.toSet());
    int withoutTheLedger = database.auditor(drafts, Duration.ofSeconds(10)).status().stateChecks();

    assertThat(covered).hasSize(auditor.status().stateChecks() - withoutTheLedger);
  }

  /** The ledger is read first, so tickets can be newer than what is known about their payment. */
  @Test
  void ticketsAreNotAccusedBeforeTheLedgerHasBeenReadAgain() throws Exception {
    provider.hidden = provider.size();
    assertThat(auditor.runOnce()).isEmpty();

    provider.hidden = 0;

    assertThat(findings()).isEmpty();
  }

  @Test
  void moneyOnItsWayIsAccusedOnlyAfterTheGrace() throws Exception {
    auditor.runOnce();
    provider.write("captured", DECLINED, EVENT, 100);
    sql("UPDATE purchase SET status = 'PENDING' WHERE id = :id", DECLINED);

    assertThat(auditor.runOnce()).isEmpty();
    assertThat(auditor.runOnce()).isEmpty();
    Thread.sleep(SETTLE_GRACE.plusMillis(50));

    assertThat(checks(auditor.runOnce())).isEmpty();
    assertThat(checks(auditor.runOnce())).containsExactly("money/without-ticket");
  }

  /** The sale gave up, and then its request arrived at the provider after all. */
  @Test
  void moneyForAPurchaseThatFailedIsAccusedOnlyAfterTheGrace() throws Exception {
    auditor.runOnce();
    provider.write("captured", DECLINED, EVENT, 100);

    assertThat(checks(auditor.runOnce())).isEmpty();
    assertThat(checks(auditor.runOnce())).isEmpty();
    Thread.sleep(SETTLE_GRACE.plusMillis(50));

    assertThat(findings())
        .containsExactlyInAnyOrder(
            "money/without-ticket", "money/status-differs", "money/event-does-not-add-up");
  }

  @Test
  void smallRefundDoesNotGiveTheSaleMoreTime() throws Exception {
    auditor.runOnce();
    provider.write("captured", DECLINED, EVENT, 100);
    auditor.runOnce();
    Thread.sleep(SETTLE_GRACE.plusMillis(50));
    provider.write("refunded", DECLINED, EVENT, 1);

    auditor.runOnce();
    assertThat(checks(auditor.runOnce())).contains("money/without-ticket");
  }

  /** The database was set up again and the provider was not, so its event 1 is another one. */
  @Test
  void paymentsFromBeforeTheEventAreOnlyCounted() throws Exception {
    auditor.runOnce();
    provider.clock = Clock.offset(provider.clock, Duration.ofHours(-1));
    provider.write("captured", UUID.randomUUID(), EVENT, 100);

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().money().unchecked()).isEqualTo(1);
  }

  @Test
  void withoutTheLedgerTheAuditorIsBlindAndAccusesNobody() throws Exception {
    auditor.runOnce();
    provider.down = true;
    sql("UPDATE seat SET price_cents = 200 WHERE event_id = 1", null);

    assertThat(findings()).isEmpty();
    Thread.sleep(GAP_GRACE.toMillis());
    assertThat(auditor.runOnce()).isEmpty();
    assertThat(auditor.status().blind()).isTrue();
    provider.down = false;

    assertThat(findings()).contains("money/ticket-not-paid");
    assertThat(auditor.status().blind()).isFalse();
  }

  @Test
  void openFindingDoesNotEndBecauseTheLedgerIsGone() throws Exception {
    auditor.runOnce();
    sql("UPDATE seat SET price_cents = 200 WHERE event_id = 1", null);
    assertThat(findings()).contains("money/ticket-not-paid");
    provider.down = true;

    assertThat(findings()).isEmpty();
    provider.down = false;

    assertThat(findings()).as("it is still the same one").isEmpty();
  }

  @Test
  void restartedAuditorGoesOnWhereItStopped() throws Exception {
    auditor.runOnce();
    MoneyStatus before = auditor.status().money();
    auditor = auditor();
    provider.write("refunded", SOLD, EVENT, 200);

    assertThat(findings()).contains("money/ticket-not-paid");
    assertThat(auditor.status().money().payments()).isEqualTo(before.payments());
    assertThat(auditor.status().money().refundedCents()).isEqualTo(before.refundedCents() + 200);
  }

  /** What is left of the ledger is read again, and the refund for seat 3 is no longer in it. */
  @Test
  void providerThatLostItsNewestEntriesIsReadAgain() throws Exception {
    auditor.runOnce();
    provider.lose(2);

    assertThat(all())
        .extracting(Finding::checkId, Finding::seatNo)
        .containsExactlyInAnyOrder(
            tuple("money/status-differs", 3), tuple("money/without-ticket", 3));
    assertThat(auditor.status().blind()).isFalse();
  }

  /** Nobody can prove anything about the old purchases any more, so they are only counted. */
  @Test
  void newLedgerIsReadFromItsBeginningAndOldPurchasesAreCounted() throws Exception {
    auditor.runOnce();
    int read = provider.size();
    provider.beginNewLedger();
    provider.write("captured", DECLINED, EVENT, 100);
    while (provider.size() <= read) {
      provider.write("created", UUID.randomUUID(), EVENT, 100);
    }

    assertThat(all())
        .extracting(Finding::checkId, Finding::seatNo)
        .containsExactlyInAnyOrder(
            tuple("money/status-differs", 4), tuple("money/without-ticket", 4));
    assertThat(auditor.status().blind()).isFalse();
    assertThat(auditor.status().money().unchecked()).as("seats 1 to 3").isEqualTo(2);
  }

  /** The refund that both of them read is stored once, or it would look like 2 refunds. */
  @Test
  void ledgerIsNotCountedTwiceIfAnotherAuditorReadsItToo() throws Exception {
    auditor.runOnce();
    provider.write("refunded", SOLD, EVENT, 200);
    Auditor faster = auditor();
    provider.meanwhile = faster::runOnce;

    assertThat(findings())
        .containsExactlyInAnyOrder(
            "money/ticket-not-paid", "money/status-differs", "money/event-does-not-add-up");
  }

  @Test
  void paymentsOfADeletedEventAreForgotten() throws Exception {
    auditor.runOnce();
    provider.write("captured", DECLINED, EVENT, 100);
    auditor.runOnce();
    for (String table : List.of("ticket", "purchase", "hold", "seat", "domain_event")) {
      core.sql("DELETE FROM " + table).update();
    }
    core.sql("DELETE FROM event").update();

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().money().unchecked()).as("the one that had not ended").isEqualTo(1);
    assertThat(
            database
                .asAuditor()
                .sql("SELECT count(*) FROM audit.provider_payment")
                .query(Long.class)
                .single())
        .isZero();
  }

  private void sql(String statement, UUID id) {
    JdbcClient client = statement.contains("audit.") ? database.asAuditor() : core;
    JdbcClient.StatementSpec spec = client.sql(statement);
    (id == null ? spec : spec.param("id", id)).update();
  }

  /** Enough rounds to be sure, and enough time for money that is only on its way. */
  private List<Finding> all() throws InterruptedException {
    List<Finding> found = new ArrayList<>(auditor.runOnce());
    Thread.sleep(SETTLE_GRACE.plusMillis(50));
    found.addAll(auditor.runOnce());
    found.addAll(auditor.runOnce());
    return found;
  }

  private Set<String> findings() throws InterruptedException {
    return checks(all());
  }

  private static Set<String> checks(List<Finding> findings) {
    return findings.stream().map(Finding::checkId).collect(Collectors.toSet());
  }

  private Auditor auditor() {
    return database.auditor(
        new Auditor.Settings(
            "", provider.url(), StubProvider.KEY, SETTLE_GRACE, drafts, GAP_GRACE));
  }

  private static UUID id(String kind, int n) {
    return UUID.fromString(kind + "0000000-0000-0000-0000-00000000000" + n);
  }
}
