package dev.doublebook.auditor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Invariants as queries. Each query returns the rows that violate it. */
final class StateAudit {

  record Check(String id, String invariant, String message, String sql) {}

  static final List<Check> CHECKS =
      List.of(
          new Check(
              "state/two-valid-tickets",
              "I1",
              "Seat has more than 1 valid ticket",
              """
              SELECT event_id, seat_no,
                     jsonb_build_object('validTickets', count(*), 'tickets', jsonb_agg(id))::text
                       AS details
                FROM ticket
               WHERE status = 'VALID'
               GROUP BY event_id, seat_no
              HAVING count(*) > 1
              """),
          new Check(
              "state/ticket-not-on-seat",
              "I1",
              "Valid ticket is not the one its seat points at",
              """
              SELECT t.event_id, t.seat_no,
                     jsonb_build_object('ticket', t.id, 'seatStatus', s.status,
                                        'seatTicket', s.ticket_id)::text AS details
                FROM ticket t
                JOIN seat s ON s.event_id = t.event_id AND s.seat_no = t.seat_no
               WHERE t.status = 'VALID' AND s.ticket_id IS DISTINCT FROM t.id
              """),
          new Check(
              "state/ticket-of-unpaid-purchase",
              "I4",
              "Valid ticket belongs to a purchase that is not paid",
              """
              SELECT t.event_id, t.seat_no,
                     jsonb_build_object('ticket', t.id, 'purchase', u.id,
                                        'purchaseStatus', u.status)::text AS details
                FROM ticket t
                JOIN purchase u ON u.id = t.purchase_id
               WHERE t.status = 'VALID' AND u.status <> 'PAID'
              """),
          new Check(
              "state/live-hold-lost-seat",
              "I2",
              "Live hold does not own a seat it was given",
              // If the clock was set back, a hold can look live again after a legal takeover.
              """
              WITH lost AS MATERIALIZED (
                SELECT h.event_id, n AS seat_no, h.id, h.expires_at, s.hold_id, s.status
                  FROM hold h
                 CROSS JOIN LATERAL unnest(h.seat_nos) AS n
                  JOIN seat s ON s.event_id = h.event_id AND s.seat_no = n
                 WHERE h.status = 'ACTIVE' AND h.expires_at > db_now()
                   AND s.hold_id IS DISTINCT FROM h.id
              )
              SELECT event_id, seat_no,
                     jsonb_build_object('hold', id, 'seatHold', hold_id,
                                        'seatStatus', status)::text AS details
                FROM lost
               WHERE NOT EXISTS (
                       SELECT 1
                         FROM domain_event d
                        WHERE d.event_id = lost.event_id AND d.seat_no = lost.seat_no
                          AND d.type = 'SEAT_HELD' AND d.hold_id <> lost.id
                          AND d.occurred_at >= lost.expires_at)
              """),
          new Check(
              "state/held-by-ended-hold",
              "I2",
              "Seat is held past now by a hold that has ended",
              """
              SELECT s.event_id, s.seat_no,
                     jsonb_build_object('hold', s.hold_id, 'holdStatus', h.status)::text AS details
                FROM seat s
                LEFT JOIN hold h ON h.id = s.hold_id
               WHERE s.status = 'HELD' AND s.held_until > db_now()
                 AND (h.id IS NULL OR h.status <> 'ACTIVE')
              """),
          new Check(
              "state/oversold",
              "I3",
              "Event has more valid tickets than seats",
              """
              SELECT e.id AS event_id, NULL::int AS seat_no,
                     jsonb_build_object('validTickets', t.valid, 'seats', s.total)::text AS details
                FROM event e
                JOIN LATERAL (SELECT count(*) AS valid FROM ticket
                               WHERE event_id = e.id AND status = 'VALID') t ON true
                JOIN LATERAL (SELECT count(*) AS total FROM seat WHERE event_id = e.id) s ON true
               WHERE t.valid > s.total
              """),
          new Check(
              "state/deadline-beyond-max",
              "I6",
              "Hold deadline is later than creation plus the maximum lifetime",
              """
              SELECT h.event_id, h.seat_nos[1] AS seat_no,
                     jsonb_build_object('hold', h.id, 'createdAt', h.created_at,
                                        'expiresAt', h.expires_at)::text AS details
                FROM hold h
                JOIN event e ON e.id = h.event_id
               WHERE h.expires_at > h.created_at + make_interval(secs => e.max_ttl_s)
              """),
          new Check(
              "state/backstop-missing",
              "I1",
              "A unique index that backs an invariant is missing or invalid",
              """
              SELECT NULL::bigint AS event_id, NULL::int AS seat_no,
                     jsonb_build_object('index', expected.name)::text AS details
                FROM (VALUES ('ticket_one_valid_per_seat'), ('hold_one_live_per_buyer'),
                             ('purchase_hold_id_key')) AS expected(name)
               WHERE NOT EXISTS (
                       SELECT 1
                         FROM pg_index i
                         JOIN pg_class c ON c.oid = i.indexrelid
                        WHERE c.relname = expected.name AND i.indisunique AND i.indisvalid)
              """));

  private final JdbcClient jdbc;

  StateAudit(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The events that have not been deleted. */
  Set<Long> events() {
    return jdbc.sql("SELECT id FROM event").query(Long.class).set();
  }

  /**
   * Every violation that exists right now.
   *
   * @param limit how many of them for each check
   */
  List<Finding> run(List<Check> checks, Map<String, Object> parameters, int limit) {
    List<Finding> findings = new ArrayList<>();
    for (Check check : checks) {
      // A stable order, or a long list would seem to end and start again with every run.
      jdbc.sql("SELECT * FROM (" + check.sql() + ") AS v ORDER BY event_id, seat_no LIMIT :limit")
          .params(parameters)
          .param("limit", limit)
          .query((rs, n) ->
              Finding.condition(
                  check.invariant(),
                  check.id(),
                  rs.getObject("event_id", Long.class),
                  rs.getObject("seat_no", Integer.class),
                  check.message(),
                  rs.getString("details")))
          .list()
          .forEach(findings::add);
    }
    return findings;
  }
}
