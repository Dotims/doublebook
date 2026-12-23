package dev.doublebook.auditor;

import dev.doublebook.auditor.ProviderLedger.Entry;
import dev.doublebook.auditor.ProviderLedger.Page;
import dev.doublebook.auditor.StateAudit.Check;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * Compares the tickets with the money that the provider says it has. What the core knows about a
 * payment is never used, because it is one of the things that can be wrong.
 */
final class MoneyAudit {

  /** The price comes from the seats, so a purchase with a wrong amount is noticed too. */
  private static final String WORTH =
      """
      SELECT t.purchase_id, t.event_id, min(t.seat_no) AS seat_no, count(*) AS tickets,
             sum(s.price_cents) AS cents
        FROM ticket t
        JOIN seat s ON s.event_id = t.event_id AND s.seat_no = t.seat_no
       WHERE t.status = 'VALID'
       GROUP BY t.purchase_id, t.event_id
      """;

  private static final String KEPT =
      """
      SELECT purchase_id, sum(captured_cents) AS captured, sum(refunded_cents) AS refunded,
             max(captured_at) AS captured_at,
             sum(CASE currency WHEN 'EUR' THEN captured_cents - refunded_cents ELSE 0 END) AS cents
        FROM audit.provider_payment
       GROUP BY purchase_id
      """;

  /** A purchase from before a loss is only compared if the provider still knows it. */
  private static final String KNOWN_FROM =
      "(SELECT coalesce(max(lost_at), '-infinity') FROM audit.provider_ledger)";

  static final List<Check> CHECKS =
      List.of(
          new Check(
              "money/ticket-not-paid",
              "I4",
              "Valid tickets are worth more than the provider was paid for them",
              """
              SELECT w.event_id, w.seat_no,
                     jsonb_build_object('purchase', w.purchase_id, 'tickets', w.tickets,
                                        'worth', w.cents, 'captured', k.captured,
                                        'refunded', k.refunded)::text AS details
                FROM (%s) w
                JOIN purchase u ON u.id = w.purchase_id
                LEFT JOIN (%s) k ON k.purchase_id = w.purchase_id
               WHERE coalesce(k.cents, 0) < w.cents
                 AND (k.purchase_id IS NOT NULL OR u.created_at > %s)
              """
                  .formatted(WORTH, KEPT, KNOWN_FROM)),
          new Check(
              "money/without-ticket",
              "I5",
              "The provider keeps money for which there are no tickets",
              """
              SELECT p.event_id, h.seat_nos[1] AS seat_no,
                     jsonb_build_object('payment', p.id, 'purchase', p.purchase_id,
                                        'status', u.status, 'worth', coalesce(w.cents, 0),
                                        'captured', p.captured_cents,
                                        'refunded', p.refunded_cents)::text AS details
                FROM audit.provider_payment p
                JOIN event e ON e.id = p.event_id
                LEFT JOIN (%s) w ON w.purchase_id = p.purchase_id
                LEFT JOIN purchase u ON u.id = p.purchase_id
                LEFT JOIN hold h ON h.id = u.hold_id
               WHERE p.captured_cents - p.refunded_cents > coalesce(w.cents, 0)
                 AND p.captured_at < clock_timestamp() - make_interval(secs => :settleGrace)
              """
                  .formatted(WORTH)),
          new Check(
              "money/refunded-too-much",
              "I5",
              "The provider has given back more than it took",
              """
              SELECT p.event_id, h.seat_nos[1] AS seat_no,
                     jsonb_build_object('payment', p.id, 'purchase', p.purchase_id,
                                        'captured', p.captured_cents,
                                        'refunded', p.refunded_cents)::text AS details
                FROM audit.provider_payment p
                LEFT JOIN purchase u ON u.id = p.purchase_id
                LEFT JOIN hold h ON h.id = u.hold_id
               WHERE p.refunded_cents > p.captured_cents
              """),
          new Check(
              "money/event-does-not-add-up",
              "I5",
              "Money and tickets of an event differ although no payment is on its way",
              """
              SELECT e.id AS event_id, NULL::int AS seat_no,
                     jsonb_build_object('payments', coalesce(k.payments, 0),
                                        'kept', coalesce(k.cents, 0),
                                        'tickets', coalesce(w.tickets, 0),
                                        'worth', coalesce(w.cents, 0))::text AS details
                FROM event e
                LEFT JOIN (SELECT event_id, count(*) AS payments,
                                  sum(captured_cents - refunded_cents) AS cents
                             FROM audit.provider_payment
                            WHERE currency = 'EUR'
                            GROUP BY event_id) k ON k.event_id = e.id
                LEFT JOIN (SELECT event_id, sum(tickets) AS tickets, sum(cents) AS cents
                             FROM (%s) w
                            GROUP BY event_id) w ON w.event_id = e.id
               WHERE coalesce(k.cents, 0) <> coalesce(w.cents, 0)
                 AND e.created_at > %s
                 AND NOT EXISTS (SELECT 1 FROM purchase u
                                  WHERE u.event_id = e.id
                                    AND u.status IN ('PENDING', 'REFUND_PENDING'))
                 AND NOT EXISTS (SELECT 1 FROM audit.provider_payment p
                                  WHERE p.event_id = e.id AND p.captured_cents > p.refunded_cents
                                    AND p.captured_at
                                          > clock_timestamp() - make_interval(secs => :settleGrace)
                                    AND NOT EXISTS (SELECT 1 FROM ticket t
                                                     WHERE t.purchase_id = p.purchase_id
                                                       AND t.status = 'VALID'))
              """
                  .formatted(WORTH, KNOWN_FROM)),
          new Check(
              "money/status-differs",
              "I9",
              "The provider's ledger leads to another end of the purchase",
              """
              SELECT u.event_id, h.seat_nos[1] AS seat_no,
                     jsonb_build_object('purchase', u.id, 'status', u.status,
                                        'captured', k.captured, 'refunded', k.refunded)::text
                       AS details
                FROM purchase u
                JOIN hold h ON h.id = u.hold_id
                LEFT JOIN (%s) k ON k.purchase_id = u.id
               WHERE (k.purchase_id IS NOT NULL OR u.created_at > %s)
                 AND CASE u.status
                       WHEN 'PAID' THEN coalesce(k.captured, 0) = 0 OR k.refunded > 0
                       WHEN 'REFUNDED' THEN coalesce(k.captured, 0) = 0 OR k.refunded < k.captured
                       WHEN 'FAILED' THEN k.captured_at
                         < clock_timestamp() - make_interval(secs => :settleGrace)
                     END
              """
                  .formatted(KEPT, KNOWN_FROM)));

  private record Position(String ledger, long readTo) {}

  /** The checks of the database wait for this one, so it may not take long. */
  private static final Duration ROUND = Duration.ofSeconds(2);

  /** More than elsewhere, because most of what is found is only on its way. */
  private static final int LIMIT = 1000;

  private static final Logger log = LoggerFactory.getLogger(MoneyAudit.class);

  private final ProviderLedger provider;
  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;
  private final StateAudit state;
  private final Duration settleGrace;
  private final Instant startedAt = Instant.now();
  private final JsonMapper json =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

  private Set<Finding> suspects = Set.of();
  private boolean complete;
  private boolean failing;
  private volatile Instant completeUntil;
  private volatile MoneyStatus last = new MoneyStatus(0, 0, 0, 0, null, 0);

  MoneyAudit(
      ProviderLedger provider,
      JdbcClient jdbc,
      TransactionTemplate transaction,
      StateAudit state,
      Duration settleGrace) {
    this.provider = provider;
    this.jdbc = jdbc;
    this.transaction = transaction;
    this.state = state;
    this.settleGrace = settleGrace;
  }

  /** Never fails, because the rest can be checked without the provider. The lag shows a problem. */
  void read() {
    Instant start = Instant.now();
    complete = false;
    try {
      complete = readUntil(start.plus(ROUND));
      failing = false;
    } catch (RuntimeException e) {
      if (!failing) {
        log.warn("The provider's ledger cannot be read: {}", e.toString());
      }
      failing = true;
    }
    if (complete) {
      completeUntil = start;
    }
  }

  /**
   * Where the tickets and the ledger disagree. The database is read last, so a ticket can be newer
   * than what is known about its payment. A finding only counts if it was there before the ledger
   * was read to its end, and is still there.
   *
   * @param known whether a finding is on record and has not ended
   */
  List<Finding> run(Predicate<Finding> known) {
    List<Finding> found =
        state.run(CHECKS, Map.of("settleGrace", settleGrace.toMillis() / 1000.0), LIMIT);
    List<Finding> certain =
        found.stream().filter(f -> complete && suspects.contains(f) || known.test(f)).toList();
    suspects = Set.copyOf(found);
    if (complete) {
      forget();
    }
    last = totals();
    return certain;
  }

  Duration lag() {
    Instant until = completeUntil;
    return Duration.between(until == null ? startedAt : until, Instant.now());
  }

  MoneyStatus status() {
    MoneyStatus s = last;
    return new MoneyStatus(
        s.payments(),
        s.capturedCents(),
        s.refundedCents(),
        s.unchecked(),
        completeUntil,
        lag().toMillis() / 1000.0);
  }

  /**
   * @return false if there was more than could be read in time
   */
  private boolean readUntil(Instant giveUp) {
    while (Instant.now().isBefore(giveUp)) {
      Position position =
          jdbc.sql("SELECT ledger, read_to FROM audit.provider_ledger")
              .query(Position.class)
              .optional()
              .orElse(new Position("", 0));
      Page page = provider.after(position.readTo());
      if (!page.ledger().equals(position.ledger()) || page.last() < position.readTo()) {
        transaction.executeWithoutResult(status -> begin(page.ledger()));
      } else if (page.entries().isEmpty()) {
        return true;
      } else {
        transaction.executeWithoutResult(status -> store(position, page.entries()));
      }
    }
    return false;
  }

  /** The first ledger, or the provider has lost what was read before and is asked again. */
  private void begin(String ledger) {
    int lost =
        jdbc.sql(
                """
                UPDATE audit.provider_ledger
                   SET ledger = :ledger, read_to = 0, lost_at = clock_timestamp(), payments = 0,
                       captured_cents = 0, refunded_cents = 0
                """)
            .param("ledger", ledger)
            .update();
    if (lost == 0) {
      jdbc.sql("INSERT INTO audit.provider_ledger (ledger) VALUES (:ledger)")
          .param("ledger", ledger)
          .update();
    } else {
      log.warn("The provider has lost entries, so its ledger is read again");
      jdbc.sql("DELETE FROM audit.provider_payment").update();
    }
  }

  private void store(Position position, List<Entry> entries) {
    // The database may have been set up again under an old ledger, or the event may be gone.
    long unchecked =
        jdbc.sql(
                """
                WITH entry AS (
                  SELECT x.*, e.id IS NOT NULL AS comparable
                    FROM jsonb_to_recordset(CAST(:entries AS jsonb))
                           AS x(seq bigint, at timestamptz, type text, payment text,
                                purchase_id uuid, event_id bigint, cents bigint, currency text)
                    LEFT JOIN event e ON e.id = x.event_id
                                     AND e.created_at < x.at + interval '5 seconds'
                ), stored AS (
                  INSERT INTO audit.provider_payment AS p
                         (id, purchase_id, event_id, currency, captured_cents, refunded_cents,
                          captured_at, entries)
                  SELECT payment, (array_agg(purchase_id))[1], min(event_id), min(currency),
                         coalesce(sum(cents) FILTER (WHERE type = 'captured'), 0),
                         coalesce(sum(cents) FILTER (WHERE type = 'refunded'), 0),
                         CASE WHEN bool_or(type = 'captured') THEN clock_timestamp() END,
                         jsonb_agg(jsonb_build_object('seq', seq, 'at', at, 'type', type,
                                                      'cents', cents) ORDER BY seq)
                    FROM entry WHERE comparable GROUP BY payment
                  ON CONFLICT (id) DO UPDATE
                     SET captured_cents = p.captured_cents + excluded.captured_cents,
                         refunded_cents = p.refunded_cents + excluded.refunded_cents,
                         captured_at = coalesce(p.captured_at, excluded.captured_at),
                         settled = false,
                         entries = p.entries || excluded.entries
                )
                SELECT count(*) FROM entry WHERE type = 'captured' AND NOT comparable
                """)
            .param("entries", json.writeValueAsString(entries))
            .query(Long.class)
            .single();
    int moved =
        jdbc.sql(
                """
                UPDATE audit.provider_ledger
                   SET read_to = :last, payments = payments + :payments,
                       captured_cents = captured_cents + :captured,
                       refunded_cents = refunded_cents + :refunded,
                       unchecked = unchecked + :unchecked
                 WHERE ledger = :ledger AND read_to = :readTo
                """)
            .param("last", entries.getLast().seq())
            .param("payments", entries.stream().filter(e -> e.type().equals("captured")).count())
            .param("captured", sum(entries, "captured"))
            .param("refunded", sum(entries, "refunded"))
            .param("unchecked", unchecked)
            .param("ledger", position.ledger())
            .param("readTo", position.readTo())
            .update();
    if (moved != 1) {
      throw new IllegalStateException("Another auditor has read the same part of the ledger");
    }
  }

  private static long sum(List<Entry> entries, String type) {
    return entries.stream().filter(e -> e.type().equals(type)).mapToLong(Entry::cents).sum();
  }

  /** Payments of deleted events. Those that were never seen to end well are counted in public. */
  private void forget() {
    jdbc.sql(
            """
            UPDATE audit.provider_payment p SET settled = true
             WHERE NOT settled
               AND captured_cents - refunded_cents
                     = (SELECT coalesce(sum(s.price_cents), 0)
                          FROM ticket t
                          JOIN seat s ON s.event_id = t.event_id AND s.seat_no = t.seat_no
                         WHERE t.purchase_id = p.purchase_id AND t.status = 'VALID')
            """)
        .update();
    jdbc.sql(
            """
            WITH gone AS (
              DELETE FROM audit.provider_payment p
               WHERE NOT EXISTS (SELECT 1 FROM event e WHERE e.id = p.event_id)
              RETURNING settled
            )
            UPDATE audit.provider_ledger
               SET unchecked = unchecked + (SELECT count(*) FROM gone WHERE NOT settled)
             WHERE EXISTS (SELECT 1 FROM gone WHERE NOT settled)
            """)
        .update();
  }

  private MoneyStatus totals() {
    return jdbc.sql(
            """
            SELECT payments, captured_cents, refunded_cents,
                   unchecked + CASE WHEN lost_at IS NULL THEN 0 ELSE (
                     SELECT count(*) FROM purchase u
                      WHERE u.status IN ('PAID', 'REFUNDED') AND u.created_at <= lost_at
                        AND NOT EXISTS (SELECT 1 FROM audit.provider_payment p
                                         WHERE p.purchase_id = u.id)) END AS unchecked
              FROM audit.provider_ledger
            """)
        .query((rs, n) ->
            new MoneyStatus(
                rs.getLong("payments"),
                rs.getLong("captured_cents"),
                rs.getLong("refunded_cents"),
                rs.getLong("unchecked"),
                null,
                0))
        .optional()
        .orElse(last);
  }
}
