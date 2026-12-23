package dev.doublebook.auditor;

import dev.doublebook.auditor.StateAudit.Check;
import dev.doublebook.auditor.WireEntry.Answer;
import dev.doublebook.auditor.WireEntry.Session;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * What visitors were told. It is written down from the log of the edges and compared with the
 * core's tables for as long as the event exists, so an answer that stops being true is noticed too.
 */
final class WireAudit implements AutoCloseable {

  static final List<Check> CHECKS =
      List.of(
          new Check(
              "wire/two-tickets-for-a-seat",
              "I1",
              "Visitors were told about 2 tickets for the same seat",
              """
              SELECT a.event_id, told.seat_no,
                     jsonb_build_object('tickets', jsonb_agg(DISTINCT told.ticket))::text AS details
                FROM audit.wire_answer a
               CROSS JOIN LATERAL unnest(a.seats, a.tickets) AS told(seat_no, ticket)
               WHERE told.ticket IS NOT NULL
               GROUP BY a.event_id, told.seat_no
              HAVING count(DISTINCT told.ticket) > 1
              """),
          new Check(
              "wire/answer-does-not-fit",
              "I7",
              "The answer does not belong to the request",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq, 'answer', a.misfit)::text
                       AS details
                FROM audit.wire_answer a
               WHERE a.misfit IS NOT NULL
              """),
          new Check(
              "wire/key-with-two-results",
              "I7",
              "Requests with the same key had 2 different results",
              """
              SELECT b.event_id, b.seats[1] AS seat_no,
                     jsonb_build_object('edges', jsonb_build_array(a.edge, b.edge),
                                        'seqs', jsonb_build_array(a.seq, b.seq))::text AS details
                FROM audit.wire_answer a
                JOIN audit.wire_answer b ON b.session = a.session AND b.key = a.key AND b.id > a.id
               WHERE NOT (a.purchase_id IS NOT NULL AND a.purchase_id = b.purchase_id
                          AND a.hold_id = b.hold_id AND a.misfit IS NULL AND b.misfit IS NULL
                          -- The same purchase, once before its tickets were issued.
                          AND (a.tickets IS NULL OR b.tickets IS NULL))
              """),
          new Check(
              "wire/owner-differs",
              "I8",
              "The hold or the ticket belongs to someone other than the visitor who got it",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq, 'visitor', s.buyer_id,
                                        'holdOwner', h.buyer_id, 'ticketOwner', t.buyer_id)::text
                       AS details
                FROM audit.wire_answer a
                JOIN audit.wire_session s ON s.session = a.session
                LEFT JOIN hold h ON h.id = a.hold_id AND h.buyer_id <> s.buyer_id
                LEFT JOIN ticket t ON t.id = ANY (a.tickets) AND t.buyer_id <> s.buyer_id
               WHERE h.id IS NOT NULL OR t.id IS NOT NULL
              """),
          new Check(
              "wire/session-never-issued",
              "I8",
              "A token worked although no visitor was ever given it",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq)::text AS details
                FROM audit.wire_answer a
                LEFT JOIN audit.wire_session s ON s.session = a.session
               WHERE s.session IS NULL
                 AND a.at > :sessionsKnownFrom AND a.at < :sessionsKnownUntil
              """),
          new Check(
              "wire/session-expired",
              "I8",
              "A token worked after its expiry",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq, 'at', a.at,
                                        'expiresAt', s.expires_at)::text AS details
                FROM audit.wire_answer a
                JOIN audit.wire_session s ON s.session = a.session
               WHERE a.at > s.expires_at + interval '5 seconds'
              """),
          new Check(
              "wire/hold-not-in-database",
              "I11",
              "A visitor was told about a hold that the database does not have",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq, 'hold', a.hold_id)::text
                       AS details
                FROM audit.wire_answer a
                JOIN event e ON e.id = a.event_id
                LEFT JOIN hold h ON h.id = a.hold_id AND h.event_id = a.event_id
                                AND h.seat_nos @> a.seats AND h.seat_nos <@ a.seats
               WHERE a.operation = 'HOLD' AND a.hold_id IS NOT NULL AND h.id IS NULL
              """),
          new Check(
              "wire/ticket-not-in-database",
              "I11",
              "A visitor was told about a ticket that the database does not have",
              """
              SELECT a.event_id, told.seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq, 'ticket', told.ticket)::text
                       AS details
                FROM audit.wire_answer a
                JOIN event e ON e.id = a.event_id
               CROSS JOIN LATERAL unnest(a.seats, a.tickets) AS told(seat_no, ticket)
                LEFT JOIN ticket t ON t.id = told.ticket AND t.event_id = a.event_id
                                  AND t.seat_no = told.seat_no AND t.purchase_id = a.purchase_id
               WHERE told.ticket IS NOT NULL AND t.id IS NULL
              """),
          new Check(
              "wire/purchase-not-in-database",
              "I11",
              "A visitor was told about a purchase that the database does not have",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq,
                                        'purchase', a.purchase_id)::text AS details
                FROM audit.wire_answer a
                JOIN event e ON e.id = a.event_id
                LEFT JOIN purchase u ON u.id = a.purchase_id AND u.hold_id = a.hold_id
               WHERE a.purchase_id IS NOT NULL AND u.id IS NULL
              """),
          new Check(
              "wire/release-not-in-database",
              "I11",
              "A visitor was told that a hold was released, and it was not",
              """
              SELECT a.event_id, a.seats[1] AS seat_no,
                     jsonb_build_object('edge', a.edge, 'seq', a.seq, 'hold', h.id,
                                        'holdStatus', h.status)::text AS details
                FROM audit.wire_answer a
                JOIN hold h ON h.id = a.hold_id
               WHERE a.operation = 'RELEASE' AND h.status <> 'RELEASED'
              """));

  /** A session issued before this long ago has expired. */
  private static final Duration SESSION_LIFE = Duration.ofHours(13);

  private static final Logger log = LoggerFactory.getLogger(WireAudit.class);

  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;
  private final WireFeed feed;
  private final Duration grace;
  private final Instant startedAt = Instant.now();
  private final JsonMapper json =
      JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();

  private Map<String, EdgeLog> edges;
  private boolean failing;
  private Instant sessionsKnownFrom = Instant.EPOCH;
  private Instant completeUntil;
  private volatile WireStatus last = new WireStatus(0, 0, 0, 0, 0, 0, 0, null, 0);

  WireAudit(
      String bootstrapServers, JdbcClient jdbc, TransactionTemplate transaction, Duration grace) {
    this.jdbc = jdbc;
    this.transaction = transaction;
    this.grace = grace;
    this.feed = new WireFeed(bootstrapServers, jdbc, transaction);
  }

  /** Never fails, because the database can be checked without the log. The lag shows a problem. */
  void read() {
    Instant now = Instant.now();
    try {
      if (edges == null) {
        edges = load();
      }
      if (feed.poll(this::accept)) {
        transaction.executeWithoutResult(status -> settle(now));
        sessionsKnownFrom = sessionsKnownFrom();
        completeUntil = completeUntil(now);
      }
      last = snapshot();
      failing = false;
    } catch (RuntimeException e) {
      if (!failing) {
        log.warn("The log of the edges cannot be read: {}", e.toString());
      }
      failing = true;
      // The transaction was rolled back, so the memory may be ahead of what is stored.
      edges = null;
      feed.close();
    }
  }

  Duration lag() {
    Instant until = last.completeUntil();
    return Duration.between(until == null ? startedAt : until, Instant.now());
  }

  WireStatus status() {
    WireStatus s = last;
    return new WireStatus(
        s.attempts(),
        s.granted(),
        s.refused(),
        s.unanswered(),
        s.missing(),
        s.unchecked(),
        s.edgesLost(),
        s.completeUntil(),
        lag().toMillis() / 1000.0);
  }

  /**
   * The time in which a token can only work if its session has been read from the log. It ends a
   * little early, because the clocks of 2 edges may differ.
   */
  Map<String, Object> parameters() {
    Instant until = completeUntil == null ? Instant.EPOCH : completeUntil.minus(grace);
    return Map.of(
        "sessionsKnownFrom", sessionsKnownFrom.atOffset(ZoneOffset.UTC),
        "sessionsKnownUntil", until.atOffset(ZoneOffset.UTC));
  }

  @Override
  public void close() {
    feed.close();
  }

  private void accept(List<WireEntry> batch) {
    Instant now = Instant.now();
    List<Session> sessions = new ArrayList<>();
    List<Answer> answers = new ArrayList<>();
    Set<String> changed = new HashSet<>();
    for (WireEntry entry : batch) {
      EdgeLog edge = edges.computeIfAbsent(entry.edge(), e -> new EdgeLog());
      changed.add(entry.edge());
      switch (entry) {
        case WireEntry.Count count -> edge.read(count, now);
        case WireEntry.Attempt attempt when edge.read(attempt, now) -> {
          switch (attempt.told()) {
            case Session session -> sessions.add(session);
            case Answer answer -> answers.add(answer);
            case null -> {
              if (attempt.aboutSeats() && attempt.status() >= 200 && attempt.status() < 300) {
                edge.addUnchecked(1);
              }
            }
          }
        }
        case WireEntry.Attempt readBefore -> {}
      }
    }
    store(sessions);
    storeAnswers(answers).forEach(edge -> edges.get(edge).addUnchecked(1));
    changed.forEach(this::save);
  }

  private void settle(Instant now) {
    edges.forEach((id, edge) -> {
      if (edge.isOpen()) {
        edge.settle(now, grace);
        save(id);
      }
    });
    jdbc.sql(
            """
            DELETE FROM audit.wire_answer a
             WHERE NOT EXISTS (SELECT 1 FROM event e WHERE e.id = a.event_id)
            """)
        .update();
    jdbc.sql(
            """
            DELETE FROM audit.wire_session s
             WHERE s.expires_at < clock_timestamp() - interval '1 hour'
               AND NOT EXISTS (SELECT 1 FROM audit.wire_answer a WHERE a.session = s.session)
            """)
        .update();
  }

  /** What was lost may have been a session, and nobody can know that one. */
  private Instant sessionsKnownFrom() {
    return Stream.concat(Stream.of(feed.brokenAt()), edges.values().stream().map(EdgeLog::lossAt))
        .filter(Objects::nonNull)
        .max(Instant::compareTo)
        .map(loss -> loss.plus(SESSION_LIFE))
        .orElse(Instant.EPOCH);
  }

  /**
   * The moment that every open log has reached. An edge that is not known yet has served nobody.
   */
  private Instant completeUntil(Instant readAt) {
    Instant until = readAt;
    for (EdgeLog edge : edges.values()) {
      if (edge.isOpen()) {
        if (edge.completeUntil() == null) {
          return completeUntil;
        }
        until = until.isBefore(edge.completeUntil()) ? until : edge.completeUntil();
      }
    }
    return until;
  }

  private void store(List<Session> sessions) {
    if (sessions.isEmpty()) {
      return;
    }
    jdbc.sql(
            """
            INSERT INTO audit.wire_session (session, buyer_id, expires_at)
            SELECT session, buyer_id, expires_at
              FROM jsonb_to_recordset(CAST(:sessions AS jsonb))
                     AS s(session text, buyer_id uuid, expires_at timestamptz)
            ON CONFLICT DO NOTHING
            """)
        .param("sessions", json.writeValueAsString(sessions))
        .update();
  }

  /**
   * The database may have been set up again under an old log, or the event may be gone already.
   *
   * @return for each answer that has no event to be compared with, the edge that wrote it
   */
  private List<String> storeAnswers(List<Answer> answers) {
    if (answers.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            WITH told AS (
              SELECT a.edge, a.seq, a.at, a.operation, a.session, a.key, e.id AS event_id,
                     a.hold_id, a.purchase_id, coalesce(a.seats, h.seat_nos) AS seats, a.tickets,
                     a.misfit
                FROM jsonb_to_recordset(CAST(:answers AS jsonb))
                       AS a(edge text, seq bigint, at timestamptz, operation text, session text,
                            key text, event_id bigint, hold_id uuid, purchase_id uuid,
                            seats int[], tickets uuid[], misfit text)
                LEFT JOIN hold h ON h.id = a.hold_id
                LEFT JOIN event e ON e.id = coalesce(a.event_id, h.event_id)
                                 AND e.created_at < a.at + interval '5 seconds'
            ), stored AS (
              INSERT INTO audit.wire_answer (edge, seq, at, operation, session, key, event_id,
                                             hold_id, purchase_id, seats, tickets, misfit)
              SELECT * FROM told WHERE event_id IS NOT NULL ORDER BY at
              ON CONFLICT DO NOTHING
            )
            SELECT edge FROM told WHERE event_id IS NULL
            """)
        .param("answers", json.writeValueAsString(answers))
        .query(String.class)
        .list();
  }

  private Map<String, EdgeLog> load() {
    Map<String, EdgeLog> loaded = new HashMap<>();
    jdbc.sql("SELECT edge, state::text AS state FROM audit.wire_edge")
        .query(rs -> {
          loaded.put(rs.getString("edge"), json.readValue(rs.getString("state"), EdgeLog.class));
        });
    return loaded;
  }

  private void save(String edge) {
    jdbc.sql(
            """
            INSERT INTO audit.wire_edge (edge, state) VALUES (:edge, CAST(:state AS jsonb))
            ON CONFLICT (edge) DO UPDATE SET state = excluded.state
            """)
        .param("edge", edge)
        .param("state", json.writeValueAsString(edges.get(edge)))
        .update();
  }

  private WireStatus snapshot() {
    return new WireStatus(
        sum(EdgeLog::attempts),
        sum(EdgeLog::granted),
        sum(EdgeLog::refused),
        sum(EdgeLog::unanswered),
        sum(EdgeLog::missing),
        sum(EdgeLog::unchecked),
        edges.values().stream().filter(EdgeLog::isLost).count(),
        completeUntil,
        0);
  }

  private long sum(ToLongFunction<EdgeLog> count) {
    return edges.values().stream().mapToLong(count).sum();
  }
}
