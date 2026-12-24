package dev.doublebook.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.Finding;
import dev.doublebook.auditor.WireStatus;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The auditor compares what visitors were told with the database. A real core sells the seats, then
 * something breaks behind its back or it says something wrong, and the auditor has to notice.
 */
class WireJudgeTest {

  private static final Duration GRACE = Duration.ofSeconds(2);

  private static final RealBroker BROKER = new RealBroker();
  private static final RealDatabase DATABASE = new RealDatabase();
  private static final JdbcClient SQL = DATABASE.asCore();
  private static ConfigurableApplicationContext core;

  private record Visitor(UUID id, String token) {}

  private interface Act {
    void on(WireJudgeTest sale) throws Exception;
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
            "a hold that the database lost",
            Set.of("wire/hold-not-in-database"),
            sale -> {
              sale.hold(sale.ann, "ann-holds", 1);
              sale.loseEverythingCommitted();
            }),
        new Break(
            "a ticket that the database lost",
            Set.of(
                "wire/hold-not-in-database",
                "wire/purchase-not-in-database",
                "wire/ticket-not-in-database"),
            sale -> {
              sale.buy(sale.ann, 1);
              sale.loseEverythingCommitted();
            }),
        new Break(
            "a seat sold again after the database lost the first sale",
            Set.of(
                "wire/two-tickets-for-a-seat",
                "wire/hold-not-in-database",
                "wire/purchase-not-in-database",
                "wire/ticket-not-in-database"),
            sale -> {
              sale.buy(sale.ann, 1);
              sale.loseEverythingCommitted();
              sale.buy(sale.bob, 1);
            }),
        new Break(
            "a ticket that was only shown later and that the database lost",
            Set.of("wire/ticket-not-in-database"),
            sale -> {
              UUID hold = sale.hold(sale.ann, "ann-holds", 1);
              UUID purchase = sale.checkout(sale.ann, hold, "slow", "ann-buys");
              sale.awaitTickets(sale.ann, purchase);
              SQL.sql("DELETE FROM ticket WHERE event_id = :id").param("id", sale.event).update();
              SQL.sql("UPDATE seat SET ticket_id = NULL, status = 'FREE' WHERE event_id = :id")
                  .param("id", sale.event)
                  .update();
            }),
        new Break(
            "a release that the database lost",
            Set.of("wire/release-not-in-database"),
            sale -> {
              UUID hold = sale.hold(sale.ann, "ann-holds", 1);
              sale.release(sale.ann, hold);
              SQL.sql("UPDATE hold SET status = 'EXPIRED' WHERE id = :id")
                  .param("id", hold)
                  .update();
            }),
        new Break(
            "an answer about another seat",
            Set.of("wire/answer-does-not-fit", "wire/hold-not-in-database"),
            sale -> {
              sale.edge.answers = answer -> answer.replace("\"seats\":[1]", "\"seats\":[2]");
              sale.hold(sale.ann, "ann-holds", 1);
            }),
        new Break(
            "a repeated request with a second effect",
            Set.of("wire/key-with-two-results"),
            sale -> {
              sale.release(sale.ann, sale.hold(sale.ann, "ann-holds", 1));
              SQL.sql("DELETE FROM idempotency WHERE key = 'ann-holds'").update();
              sale.hold(sale.ann, "ann-holds", 1);
            }),
        new Break(
            "a hold that changed hands",
            Set.of("wire/owner-differs"),
            sale ->
                SQL.sql("UPDATE hold SET buyer_id = :bob WHERE id = :hold")
                    .param("bob", sale.bob.id())
                    .param("hold", sale.hold(sale.ann, "ann-holds", 1))
                    .update()),
        new Break(
            "a ticket in the name of someone else",
            Set.of("wire/owner-differs"),
            sale -> {
              sale.buy(sale.ann, 1);
              SQL.sql("UPDATE ticket SET buyer_id = :bob WHERE event_id = :event")
                  .param("bob", sale.bob.id())
                  .param("event", sale.event)
                  .update();
            }),
        new Break(
            "a token that nobody was given",
            Set.of("wire/session-never-issued"),
            sale -> {
              sale.hold(sale.unknownVisitor(), "unknown-holds", 1);
              Thread.sleep(GRACE.plusMillis(100));
            }),
        new Break(
            "a token that had expired",
            Set.of("wire/session-expired"),
            sale -> {
              String expired = Instant.now().minusSeconds(600).toString();
              sale.edge.answers = answer -> withExpiry(answer, expired);
              Visitor late = sale.visitor();
              sale.edge.answers = answer -> answer;
              sale.hold(late, "late-holds", 1);
            }));
  }

  @TempDir Path drafts;

  private StubEdge edge;
  private Auditor auditor;
  private long event;
  private Visitor ann;
  private Visitor bob;

  @BeforeAll
  static void startTheCore() {
    core = DATABASE.startCore(false);
  }

  @AfterAll
  static void stopTheCore() {
    core.close();
    BROKER.stop();
  }

  @BeforeEach
  void openASale() throws Exception {
    BROKER.deleteLines();
    auditor = newAuditor();
    // A loss in one test would keep the auditor of the next one from accusing anybody.
    DATABASE.asAuditor().sql("DELETE FROM audit.wire_edge").update();
    DATABASE.asAuditor().sql("UPDATE audit.wire_position SET broken_at = NULL").update();
    edge = new StubEdge(coreUrl(), BROKER.address());
    event =
        send(null, "POST", "/api/v1/arena/events", null, "{\"seats\":4,\"holdTtlSeconds\":60}", 201)
            .body()
            .path("id")
            .asLong();
    ann = visitor();
    bob = visitor();
    readEverything();
  }

  @AfterEach
  void close() {
    edge.close();
    auditor.runOnce();
    Told.asDescribed(auditor);
    auditor.close();
  }

  @Test
  void honestSaleRaisesNothing() throws Exception {
    UUID hold = hold(ann, "ann-holds", 2, 1);
    assertThat(hold(ann, "ann-holds", 1, 2)).as("repeated").isEqualTo(hold);
    send(bob, "POST", holds(), "bob-holds", "{\"seats\":[2]}", 409);
    checkout(ann, hold, "ann-buys");
    checkout(ann, hold, "ann-buys");
    UUID patient = hold(bob, "bob-holds-first", 4);
    UUID purchase = checkout(bob, patient, "slow", "bob-buys");
    awaitTickets(bob, purchase);
    assertThat(checkout(bob, patient, "slow", "bob-buys")).as("paid by now").isEqualTo(purchase);
    send(bob, "GET", "/api/v1/purchases/" + purchase, "bob-holds-first", "", 200);
    UUID regretted = hold(bob, "bob-holds", 3);
    release(bob, regretted);
    assertThat(hold(bob, "bob-holds", 3)).as("repeated").isEqualTo(regretted);
    send(bob, "DELETE", "/api/v1/holds/" + hold, "bob-holds", "", 404);
    send(null, "POST", holds(), "no-token", "{\"seats\":[4]}", 401);

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().blind()).isFalse();
    assertThat(auditor.status().wire())
        .extracting(
            WireStatus::attempts,
            WireStatus::granted,
            WireStatus::refused,
            WireStatus::unanswered,
            WireStatus::missing,
            WireStatus::unchecked,
            WireStatus::edgesLost)
        .containsExactly(13L, 10L, 3L, 0L, 0L, 0L, 0L);
  }

  @ParameterizedTest
  @MethodSource("breaks")
  void brokenPromiseIsNoticedByTheRightChecks(Break broken) throws Exception {
    broken.act().on(this);

    assertThat(findings()).containsExactlyInAnyOrderElementsOf(broken.caughtBy());
    assertThat(findings()).as("counted once").isEmpty();
  }

  @Test
  void everyCheckOfTheLogHasABreakThatTriggersIt() {
    Set<String> covered = breaks().flatMap(b -> b.caughtBy().stream()).collect(Collectors.toSet());
    int withoutTheLog = DATABASE.auditor(drafts, GRACE).status().stateChecks();

    assertThat(covered).hasSize(auditor.status().stateChecks() - withoutTheLog);
  }

  @Test
  void promiseIsCheckedForAsLongAsTheEventExists() throws Exception {
    buy(ann, 1);
    assertThat(findings()).isEmpty();

    loseEverythingCommitted();

    assertThat(findings()).contains("wire/ticket-not-in-database");
    assertThat(auditor.violations().getLast().evidence())
        .contains("\"answers\"", "CHECKOUT")
        .doesNotContain(ann.id() + "-buys");
  }

  @Test
  void restartedAuditorGoesOnWhereItStopped() throws Exception {
    hold(ann, "ann-holds", 1);
    readEverything();
    auditor.close();
    auditor = newAuditor();

    hold(bob, "bob-holds", 2);

    assertThat(readEverything().attempts()).isEqualTo(2);
  }

  @Test
  void batchThatCouldNotBeStoredIsReadAgain() throws Exception {
    hold(ann, "ann-holds", 1);
    SQL.sql("REVOKE SELECT ON hold FROM auditor").update();
    try {
      assertThatThrownBy(auditor::runOnce).isInstanceOf(DataAccessException.class);
    } finally {
      SQL.sql("GRANT SELECT ON hold TO auditor").update();
    }
    assertThat(storedAnswers()).isZero();

    assertThat(readEverything().attempts()).isEqualTo(1);
    assertThat(storedAnswers()).isEqualTo(1);
  }

  @Test
  void attemptThatNeverReachedTheLogIsReportedAsMissing() throws Exception {
    edge.lose();
    hold(ann, "ann-holds", 1);
    readEverything();
    Thread.sleep(GRACE.plusMillis(100));

    assertThat(auditor.runOnce()).isEmpty();
    assertThat(auditor.status().blind()).isTrue();
    assertThat(readEverything().missing()).isEqualTo(1);
    assertThat(auditor.status().blind()).isFalse();
  }

  static Stream<Break> losses() {
    return Stream.of(
        new Break(
            "an attempt was lost",
            Set.of(),
            sale -> {
              sale.edge.lose();
              sale.readEverything();
              Thread.sleep(GRACE.plusMillis(100));
            }),
        new Break("the log was replaced", Set.of(), WireJudgeTest::replaceTheLog),
        new Break("the log was cut", Set.of(), WireJudgeTest::cutTheLog));
  }

  /** What was lost may have been the session. */
  @ParameterizedTest
  @MethodSource("losses")
  void unknownTokenIsNoAccusationAfterALoss(Break loss) throws Exception {
    loss.act().on(this);
    readEverything();

    hold(unknownVisitor(), "unknown-holds", 1);
    Thread.sleep(GRACE.plusMillis(100));

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().blind()).isFalse();
  }

  /** The clock of one edge is behind, and the other has not reported its session yet. */
  @Test
  void unknownTokenIsNoAccusationBeforeEveryEdgeHasReported() throws Exception {
    try (StubEdge other = new StubEdge(coreUrl(), BROKER.address())) {
      other.count();
      Visitor eve = unknownVisitor();
      edge.clock = Clock.offset(edge.clock, GRACE.dividedBy(-2));
      hold(eve, "eve-holds", 1);
      edge.clock = Clock.systemUTC();

      assertThat(findings()).isEmpty();
    }
  }

  /** Two at once is a mistake. It must not damage what is stored. */
  @Test
  void auditorThatFellBehindAnotherOneStartsFromWhatIsStored() throws Exception {
    try (Auditor other = newAuditor()) {
      other.runOnce();
      hold(ann, "ann-holds", 1);
      readEverything();

      other.runOnce();
      assertThat(other.status().wire().attempts()).as("read by the first one").isZero();
      other.runOnce();
      assertThat(other.status().wire().attempts()).isEqualTo(1);
    }
  }

  @Test
  void databaseIsCheckedWhileTheBrokerIsDown() throws Exception {
    UUID hold = hold(ann, "ann-holds", 1);
    assertThat(findings()).isEmpty();
    BROKER.freeze();
    try {
      SQL.sql("UPDATE hold SET expires_at = created_at + interval '1 day' WHERE id = :id")
          .param("id", hold)
          .update();

      assertThat(auditor.runOnce())
          .extracting(Finding::checkId)
          .containsExactly("state/deadline-beyond-max");
      assertThat(auditor.status().blind()).isTrue();
    } finally {
      BROKER.unfreeze();
    }

    readEverything();
    assertThat(auditor.status().blind()).isFalse();
  }

  @Test
  void auditorIsBlindWhileTheLogIsGone() throws Exception {
    edge.close();
    auditor.runOnce();
    BROKER.deleteLog();
    try {
      auditor.runOnce();
      Thread.sleep(GRACE.plusMillis(100));

      auditor.runOnce();
      assertThat(auditor.status().blind()).isTrue();
    } finally {
      BROKER.createLog();
    }
    edge = new StubEdge(coreUrl(), BROKER.address());
    readEverything();
    assertThat(auditor.status().blind()).isFalse();
  }

  @Test
  void newLogIsReadFromItsBeginning() throws Exception {
    hold(ann, "ann-holds", 1);
    replaceTheLog();

    hold(bob, "bob-holds", 2);

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().wire().attempts()).isEqualTo(2);
  }

  @Test
  void linesThatWereDeletedBeforeTheyWereReadAreMissing() throws Exception {
    auditor.close();
    UUID hold = hold(ann, "ann-holds", 1);
    BROKER.deleteLines();
    checkout(ann, hold, "ann-buys");
    auditor = newAuditor();

    assertThat(readEverything().attempts()).isEqualTo(1);
    Thread.sleep(GRACE.plusMillis(100));
    assertThat(readEverything().missing()).isEqualTo(1);
  }

  @Test
  void logThatBecameShorterIsReadAgainAndCountedOnce() throws Exception {
    hold(ann, "ann-holds", 1);
    cutTheLog();

    hold(bob, "bob-holds", 2);

    assertThat(readEverything().attempts()).isEqualTo(2);
    assertThat(auditor.status().blind()).isFalse();
  }

  @Test
  void answerAboutADeletedEventCannotBeChecked() throws Exception {
    buy(ann, 1);
    readEverything();
    assertThat(storedAnswers()).isEqualTo(2);
    hold(bob, "bob-holds", 2);
    loseEverythingCommitted();
    SQL.sql("DELETE FROM seat WHERE event_id = :event").param("event", event).update();
    SQL.sql("DELETE FROM event WHERE id = :event").param("event", event).update();

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().wire().unchecked()).isEqualTo(1);
    assertThat(storedAnswers()).isZero();
  }

  /** The database was set up again, and an old line talks about another event with this number. */
  @Test
  void answerFromBeforeTheEventCannotBeChecked() throws Exception {
    edge.clock = Clock.offset(edge.clock, Duration.ofHours(-1));
    hold(ann, "ann-holds", 1);
    edge.clock = Clock.systemUTC();
    loseEverythingCommitted();

    assertThat(findings()).isEmpty();
    assertThat(auditor.status().wire().unchecked()).isEqualTo(1);
  }

  @Test
  void expiredSessionIsKeptOnlyAsLongAsAnAnswerRefersToIt() throws Exception {
    String expired = Instant.now().minus(Duration.ofHours(2)).toString();
    edge.answers = answer -> withExpiry(answer, expired);
    Visitor idle = visitor();
    Visitor late = visitor();
    edge.answers = answer -> answer;
    hold(late, "late-holds", 1);

    assertThat(findings()).containsExactly("wire/session-expired");
    assertThat(
            DATABASE
                .asAuditor()
                .sql("SELECT buyer_id FROM audit.wire_session WHERE buyer_id IN (:idle, :late)")
                .param("idle", idle.id())
                .param("late", late.id())
                .query(UUID.class)
                .list())
        .containsExactly(late.id());
  }

  private static String withExpiry(String answer, String expiry) {
    return answer.replaceAll("\"expiresAt\":\"[^\"]+\"", "\"expiresAt\":\"" + expiry + "\"");
  }

  private long storedAnswers() {
    return DATABASE
        .asAuditor()
        .sql("SELECT count(*) FROM audit.wire_answer WHERE event_id = :event")
        .param("event", event)
        .query(Long.class)
        .single();
  }

  /** As after a failover to a copy of the database that is older than the last answers. */
  private void loseEverythingCommitted() {
    for (String table : List.of("payment_step", "payment")) {
      SQL.sql(
              "DELETE FROM "
                  + table
                  + " WHERE purchase_id IN (SELECT id FROM purchase WHERE event_id = :event)")
          .param("event", event)
          .update();
    }
    for (String table : List.of("ticket", "purchase", "hold", "domain_event")) {
      SQL.sql("DELETE FROM " + table + " WHERE event_id = :event").param("event", event).update();
    }
    SQL.sql(
            """
            UPDATE seat SET status = 'FREE', hold_id = NULL, held_until = NULL, ticket_id = NULL,
                            version = 0
             WHERE event_id = :event
            """)
        .param("event", event)
        .update();
  }

  /** What the auditor finds in this sale and has not reported before. */
  private List<String> findings() {
    edge.count();
    return auditor.runOnce().stream()
        .filter(f -> f.eventId() != null && f.eventId() == event)
        .map(Finding::checkId)
        .distinct()
        .toList();
  }

  private WireStatus readEverything() {
    edge.count();
    auditor.runOnce();
    return auditor.status().wire();
  }

  /** The broker was set up again without its data. */
  private void replaceTheLog() {
    edge.close();
    auditor.runOnce();
    BROKER.deleteLog();
    BROKER.createLog();
    edge = new StubEdge(coreUrl(), BROKER.address());
  }

  /** The broker lost power and forgot its last lines, which the auditor had read already. */
  private void cutTheLog() {
    readEverything();
    DATABASE
        .asAuditor()
        .sql("UPDATE audit.wire_position SET next_offset = next_offset + 100")
        .update();
    auditor.close();
    auditor = newAuditor();
  }

  /** Has a session that the core knows and no edge has ever handed out. */
  private Visitor unknownVisitor() throws Exception {
    return visitor(edge.ask("POST", "/api/v1/sessions", null, null, ""));
  }

  private Visitor visitor() throws Exception {
    return visitor(send(null, "POST", "/api/v1/sessions", null, "", 201));
  }

  private static Visitor visitor(StubEdge.Reply session) {
    return new Visitor(
        UUID.fromString(session.body().path("buyerId").asString()),
        session.body().path("token").asString());
  }

  private UUID hold(Visitor visitor, String key, Integer... seats) throws Exception {
    String body = "{\"seats\":" + List.of(seats) + "}";
    StubEdge.Reply hold = edge.send("POST", holds(), visitor.token(), key, body);
    assertThat(hold.status()).isIn(200, 201);
    return UUID.fromString(hold.body().path("holdId").asString());
  }

  private void buy(Visitor visitor, int seat) throws Exception {
    checkout(visitor, hold(visitor, visitor.id() + "-holds", seat), visitor.id() + "-buys");
  }

  private void checkout(Visitor visitor, UUID hold, String key) throws Exception {
    checkout(visitor, hold, "ok", key);
  }

  private UUID checkout(Visitor visitor, UUID hold, String card, String key) throws Exception {
    String path = "/api/v1/holds/" + hold + "/checkout";
    StubEdge.Reply purchase =
        edge.send("POST", path, visitor.token(), key, "{\"card\":\"" + card + "\"}");
    assertThat(purchase.status()).isIn(200, 201);
    assertThat(purchase.body().path("status").asString())
        .isEqualTo(card.equals("ok") || purchase.status() == 200 ? "PAID" : "PENDING");
    return UUID.fromString(purchase.body().path("purchaseId").asString());
  }

  /** Looks as often as the page does. The log has every answer. */
  private void awaitTickets(Visitor visitor, UUID purchase) throws Exception {
    StubEdge.Reply look;
    do {
      Thread.sleep(200);
      look = send(visitor, "GET", "/api/v1/purchases/" + purchase, null, "", 200);
    } while (look.body().path("tickets").isEmpty());
  }

  private void release(Visitor visitor, UUID hold) throws Exception {
    send(visitor, "DELETE", "/api/v1/holds/" + hold, null, "", 204);
  }

  private StubEdge.Reply send(
      Visitor visitor, String method, String path, String key, String body, int expected)
      throws Exception {
    String token = visitor == null ? null : visitor.token();
    StubEdge.Reply reply = edge.send(method, path, token, key, body);
    assertThat(reply.status()).isEqualTo(expected);
    return reply;
  }

  private String holds() {
    return "/api/v1/events/" + event + "/holds";
  }

  private Auditor newAuditor() {
    return DATABASE.auditor(BROKER.address(), drafts, GRACE);
  }

  private static String coreUrl() {
    return "http://127.0.0.1:" + core.getEnvironment().getProperty("local.server.port");
  }
}
