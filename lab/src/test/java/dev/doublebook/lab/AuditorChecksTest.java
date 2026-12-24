package dev.doublebook.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.Finding;
import java.nio.file.Path;
import java.time.Duration;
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
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The auditor on the real schema. The rows are written by hand, so every check can be made to fire.
 */
class AuditorChecksTest {

  /** Seat 1 is held, seat 2 is sold, seat 3 is free, and the history agrees. */
  private static final List<String> HEALTHY_SALE =
      List.of(
          """
          INSERT INTO event (name, seat_count, hold_ttl_s, pay_ttl_s, max_ttl_s, cool_ttl_s,
                             closes_at)
          VALUES ('Checks', 3, 60, 90, 150, 30, now() + interval '1 day')
          """,
          """
          INSERT INTO buyer (id, pseudonym)
          VALUES ('b0000000-0000-0000-0000-000000000001', 'one'),
                 ('b0000000-0000-0000-0000-000000000002', 'two')
          """,
          """
          INSERT INTO hold (id, event_id, buyer_id, seat_nos, status, created_at, expires_at)
          SELECT id::uuid, 1, buyer::uuid, seats, status, now(), now() + interval '60 seconds'
            FROM (VALUES ('a0000000-0000-0000-0000-000000000001',
                          'b0000000-0000-0000-0000-000000000001', '{1}'::int[], 'ACTIVE'),
                         ('a0000000-0000-0000-0000-000000000002',
                          'b0000000-0000-0000-0000-000000000002', '{2}'::int[], 'CONVERTED'))
                   AS h(id, buyer, seats, status)
          """,
          """
          INSERT INTO seat (event_id, seat_no, section, row_no, col_no, price_cents, status,
                            hold_id, held_until, ticket_id, version)
          VALUES (1, 1, 'A', 1, 1, 100, 'HELD', 'a0000000-0000-0000-0000-000000000001',
                  (SELECT expires_at FROM hold WHERE 1 = ANY (seat_nos)), NULL, 1),
                 (1, 2, 'A', 1, 2, 100, 'SOLD', NULL, NULL,
                  'c0000000-0000-0000-0000-000000000002', 2),
                 (1, 3, 'A', 1, 3, 100, 'FREE', NULL, NULL, NULL, 0)
          """,
          """
          INSERT INTO purchase (id, hold_id, buyer_id, event_id, amount_cents, status)
          VALUES ('d0000000-0000-0000-0000-000000000002', 'a0000000-0000-0000-0000-000000000002',
                  'b0000000-0000-0000-0000-000000000002', 1, 100, 'PAID')
          """,
          """
          INSERT INTO ticket (id, event_id, seat_no, buyer_id, purchase_id, status, issued_at)
          VALUES ('c0000000-0000-0000-0000-000000000002', 1, 2,
                  'b0000000-0000-0000-0000-000000000002', 'd0000000-0000-0000-0000-000000000002',
                  'VALID', now())
          """,
          """
          INSERT INTO domain_event (type, event_id, seat_no, seat_version, hold_id, ticket_id,
                                    buyer_id, data)
          SELECT type, 1, seat_no, version, hold::uuid, ticket::uuid, buyer::uuid,
                 jsonb_build_object('deadline', now() + interval '60 seconds')
            FROM (VALUES ('SEAT_HELD', 1, 1, 'a0000000-0000-0000-0000-000000000001', NULL,
                          'b0000000-0000-0000-0000-000000000001'),
                         ('SEAT_HELD', 2, 1, 'a0000000-0000-0000-0000-000000000002', NULL,
                          'b0000000-0000-0000-0000-000000000002'),
                         ('SEAT_SOLD', 2, 2, 'a0000000-0000-0000-0000-000000000002',
                          'c0000000-0000-0000-0000-000000000002',
                          'b0000000-0000-0000-0000-000000000002'))
                   AS e(type, seat_no, version, hold, ticket, buyer)
          """);

  private static final String TICKET_BACKSTOP =
      "CREATE UNIQUE INDEX ticket_one_valid_per_seat ON ticket (event_id, seat_no)"
          + " WHERE status = 'VALID'";

  private static final String EXTRA_TICKETS =
      """
      INSERT INTO ticket (id, event_id, seat_no, buyer_id, purchase_id, status, issued_at)
      SELECT gen_random_uuid(), 1, 2, 'b0000000-0000-0000-0000-000000000002',
             'd0000000-0000-0000-0000-000000000002', 'VALID', now()
        FROM generate_series(1, %d)
      """;

  record Sabotage(String name, Set<String> caughtBy, List<String> statements) {
    @Override
    public String toString() {
      return name;
    }
  }

  static Stream<Sabotage> sabotages() {
    return Stream.of(
        new Sabotage(
            "a second valid ticket for a sold seat",
            Set.of("state/two-valid-tickets", "state/ticket-not-on-seat", "state/backstop-missing"),
            List.of("DROP INDEX ticket_one_valid_per_seat", EXTRA_TICKETS.formatted(1))),
        new Sabotage(
            "more valid tickets than seats",
            Set.of(
                "state/oversold",
                "state/two-valid-tickets",
                "state/ticket-not-on-seat",
                "state/backstop-missing"),
            List.of("DROP INDEX ticket_one_valid_per_seat", EXTRA_TICKETS.formatted(3))),
        new Sabotage(
            "a sold seat that points at another ticket",
            Set.of("state/ticket-not-on-seat"),
            List.of("UPDATE seat SET ticket_id = gen_random_uuid() WHERE seat_no = 2")),
        new Sabotage(
            "a ticket for a purchase that failed",
            Set.of("state/ticket-of-unpaid-purchase"),
            List.of("UPDATE purchase SET status = 'FAILED'")),
        new Sabotage(
            "a live hold whose seat was freed",
            Set.of("state/live-hold-lost-seat"),
            List.of(
                "UPDATE seat SET status = 'FREE', hold_id = NULL, held_until = NULL"
                    + " WHERE seat_no = 1")),
        new Sabotage(
            "a seat still held by a released hold",
            Set.of("state/held-by-ended-hold"),
            List.of(
                "UPDATE hold SET status = 'RELEASED', ended_at = now() WHERE 1 = ANY (seat_nos)")),
        new Sabotage(
            "a hold extended past the maximum",
            Set.of("state/deadline-beyond-max"),
            List.of(
                "UPDATE hold SET expires_at = created_at + interval '151 seconds'"
                    + " WHERE 2 = ANY (seat_nos)")),
        new Sabotage(
            "a dropped unique index",
            Set.of("state/backstop-missing"),
            List.of("DROP INDEX hold_one_live_per_buyer")));
  }

  @TempDir Path drafts;

  private final RealDatabase database = new RealDatabase();
  private JdbcClient core;
  private Auditor auditor;

  @BeforeEach
  void openTheSale() {
    database.migrateCore();
    core = database.asCore();
    HEALTHY_SALE.forEach(statement -> core.sql(statement).update());
    auditor = database.auditor(drafts, Duration.ofSeconds(10));
  }

  @AfterEach
  void auditorSpeaksAsDescribed() {
    Told.asDescribed(auditor);
  }

  @Test
  void healthySaleHasNoFindings() {
    assertThat(auditor.runOnce()).isEmpty();
    assertThat(auditor.status().eventsChecked()).isEqualTo(3);
  }

  @ParameterizedTest
  @MethodSource("sabotages")
  void sabotageIsCaughtByTheRightChecks(Sabotage sabotage) {
    sabotage.statements().forEach(statement -> core.sql(statement).update());

    assertThat(auditor.runOnce())
        .extracting(Finding::checkId)
        .containsExactlyInAnyOrderElementsOf(sabotage.caughtBy());
  }

  @Test
  void everyStateCheckHasASabotageThatTriggersIt() {
    Set<String> covered =
        sabotages().flatMap(s -> s.caughtBy().stream()).collect(Collectors.toSet());

    assertThat(covered).hasSize(auditor.status().stateChecks());
  }

  /** The clock was a minute ahead when the seat changed hands. By now it has been set back. */
  @Test
  void clockThatWasSetBackDoesNotBringAnOldHoldToLife() {
    takeOverSeatOne("61 seconds");

    assertThat(auditor.runOnce()).isEmpty();
  }

  @Test
  void seatTakenBeforeTheDeadlineIsAViolationWhateverTheClockDid() {
    takeOverSeatOne("59 seconds");

    assertThat(auditor.runOnce())
        .extracting(Finding::checkId)
        .containsExactlyInAnyOrder("state/live-hold-lost-seat", "history/held-while-held");
  }

  @Test
  void findingSurvivesACheckThatFailsHalfway() {
    sellSeatTwoAgain(3);
    core.sql("REVOKE SELECT ON ticket FROM auditor").update();
    assertThatThrownBy(auditor::runOnce).isInstanceOf(DataAccessException.class);
    core.sql("GRANT SELECT ON ticket TO auditor").update();

    assertThat(auditor.runOnce())
        .extracting(Finding::checkId)
        .containsExactly("history/sold-twice");
  }

  @Test
  void secondBreakOnTheSameSeatIsCountedAgain() {
    sellSeatTwoAgain(3);
    assertThat(auditor.runOnce()).hasSize(1);
    sellSeatTwoAgain(4);

    assertThat(auditor.runOnce())
        .extracting(Finding::checkId)
        .containsExactly("history/sold-twice");
    assertThat(auditor.status().violations()).isEqualTo(2);
  }

  @Test
  void lastingViolationIsCountedOnceAndAgainOnlyWhenItComesBack() {
    core.sql("DROP INDEX ticket_one_valid_per_seat").update();
    assertThat(auditor.runOnce()).hasSize(1);
    assertThat(auditor.runOnce()).as("still the same violation").isEmpty();
    core.sql(TICKET_BACKSTOP).update();
    assertThat(auditor.runOnce()).as("repaired").isEmpty();
    core.sql("DROP INDEX ticket_one_valid_per_seat").update();

    assertThat(auditor.runOnce()).as("broken again").hasSize(1);
    assertThat(auditor.status().violations()).isEqualTo(2);
  }

  @Test
  void restartedAuditorReadsTheHistoryAgainButCountsNothingTwice() {
    sellSeatTwoAgain(3);
    core.sql("DROP INDEX hold_one_live_per_buyer").update();
    assertThat(auditor.runOnce()).hasSize(2);

    Auditor restarted = database.auditor(drafts, Duration.ofSeconds(10));

    assertThat(restarted.runOnce()).isEmpty();
    assertThat(restarted.status().eventsChecked()).isEqualTo(4);
    assertThat(restarted.status().violations()).isEqualTo(2);
  }

  @Test
  void deletedSaleIsForgottenAndIsNoViolation() {
    auditor.runOnce();
    assertThat(auditor.status().seatsTracked()).isEqualTo(2);
    Stream.of("ticket", "purchase", "hold", "seat", "domain_event", "event")
        .forEach(table -> core.sql("DELETE FROM " + table).update());

    assertThat(auditor.runOnce()).isEmpty();
    assertThat(auditor.status().seatsTracked()).isZero();
    assertThat(auditor.status().blind()).isFalse();
  }

  /** Buyer two gets seat 1, which buyer one may keep for 60 seconds. */
  private void takeOverSeatOne(String later) {
    core.sql(
            """
            WITH taken AS (
              INSERT INTO hold (id, event_id, buyer_id, seat_nos, status, created_at, expires_at)
              SELECT 'a0000000-0000-0000-0000-000000000003', 1,
                     'b0000000-0000-0000-0000-000000000002', '{1}', 'ACTIVE',
                     created_at + :later::interval, expires_at + :later::interval
                FROM hold WHERE 1 = ANY (seat_nos)
              RETURNING *
            ), moved AS (
              UPDATE seat SET hold_id = taken.id, held_until = taken.expires_at, version = 2
                FROM taken WHERE seat_no = 1
            )
            INSERT INTO domain_event (type, event_id, seat_no, seat_version, hold_id, buyer_id,
                                      occurred_at, data)
            SELECT 'SEAT_HELD', 1, 1, 2, id, buyer_id, created_at,
                   jsonb_build_object('deadline', expires_at)
              FROM taken
            """)
        .param("later", later)
        .update();
  }

  private void sellSeatTwoAgain(int version) {
    core.sql(
            """
            INSERT INTO domain_event (type, event_id, seat_no, seat_version, hold_id, ticket_id,
                                      buyer_id)
            VALUES ('SEAT_SOLD', 1, 2, :version, :id, :id, :id)
            """)
        .param("version", version)
        .param("id", UUID.randomUUID())
        .update();
  }
}
