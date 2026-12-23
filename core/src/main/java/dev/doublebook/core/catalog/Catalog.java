package dev.doublebook.core.catalog;

import dev.doublebook.core.CoreProperties;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class Catalog {

  public record EventInfo(
      long id,
      String name,
      int holdTtlSeconds,
      int payTtlSeconds,
      int maxTtlSeconds,
      int seats,
      OffsetDateTime closesAt) {}

  public record SeatInfo(
      int no, String section, int row, int col, int priceCents, String status, long version) {}

  /** Its seats are numbered row by row, starting with firstSeat. */
  public record Section(String name, int firstSeat, int rows, int cols, int priceCents) {}

  /** Sections of rows by cols. Only the last row may be short. */
  public record Layout(int sections, int rows, int cols, int seats) {

    public static Layout full(int sections, int rows, int cols) {
      return new Layout(sections, rows, cols, sections * rows * cols);
    }

    public static Layout single(int seats) {
      int cols = Math.min(20, seats);
      return new Layout(1, Math.ceilDiv(seats, cols), cols, seats);
    }
  }

  private final JdbcClient jdbc;
  private final CoreProperties properties;

  Catalog(JdbcClient jdbc, CoreProperties properties) {
    this.jdbc = jdbc;
    this.properties = properties;
  }

  @Transactional
  public long createEvent(String name, Layout layout, int holdTtlSeconds, int basePriceCents) {
    return insert(name, layout, holdTtlSeconds, basePriceCents, false, properties.saleLifetime())
        .orElseThrow();
  }

  /** A small throwaway event for attack runs. Empty if the arena has no room for it. */
  @Transactional
  public Optional<Long> createArena(int seats, int holdTtlSeconds) {
    return insert(
        "Arena", Layout.single(seats), holdTtlSeconds, 5000, true, properties.arenaLifetime());
  }

  /** Seats are numbered 1..n, section by section, row by row. */
  private Optional<Long> insert(
      String name,
      Layout layout,
      int holdTtlSeconds,
      int basePriceCents,
      boolean arena,
      Duration lifetime) {
    Optional<Long> eventId =
        jdbc.sql(
                """
                INSERT INTO event (name, seat_count, hold_ttl_s, pay_ttl_s, max_ttl_s, cool_ttl_s,
                                   arena, closes_at)
                SELECT :name, :seats, :holdTtl, :payTtl, :holdTtl + :payTtl, :coolTtl, :arena,
                       db_now() + make_interval(secs => :lifetime)
                 WHERE NOT :arena
                    OR :seats + (SELECT COALESCE(sum(seat_count), 0) FROM event WHERE arena)
                       <= :arenaLimit
                RETURNING id
                """)
            .param("name", name)
            .param("seats", layout.seats())
            .param("holdTtl", holdTtlSeconds)
            .param("payTtl", Math.max(1, holdTtlSeconds * 3 / 2))
            .param("coolTtl", Math.max(1, holdTtlSeconds / 2))
            .param("arena", arena)
            .param("lifetime", lifetime.toSeconds())
            .param("arenaLimit", properties.arenaSeatLimit())
            .query(Long.class)
            .optional();
    eventId.ifPresent(id -> insertSeats(id, layout, basePriceCents));
    return eventId;
  }

  private void insertSeats(long eventId, Layout layout, int basePriceCents) {
    jdbc.sql(
            """
            INSERT INTO seat (event_id, seat_no, section, row_no, col_no, price_cents)
            SELECT :eventId,
                   n,
                   chr(65 + (n - 1) / (:rows * :cols)),
                   (n - 1) % (:rows * :cols) / :cols + 1,
                   (n - 1) % :cols + 1,
                   :basePrice + 2000 * (:sections - 1 - (n - 1) / (:rows * :cols))
              FROM generate_series(1, :seats) AS n
            """)
        .param("eventId", eventId)
        .param("sections", layout.sections())
        .param("rows", layout.rows())
        .param("cols", layout.cols())
        .param("seats", layout.seats())
        .param("basePrice", basePriceCents)
        .update();
  }

  /** Public sales, the newest first. Arena events are reachable only by their id. */
  public List<EventInfo> events() {
    return jdbc.sql(EVENT_SQL + " WHERE NOT e.arena ORDER BY e.id DESC")
        .query(EventInfo.class)
        .list();
  }

  boolean hasOpenSale() {
    return jdbc.sql("SELECT EXISTS (SELECT FROM event WHERE NOT arena AND closes_at > db_now())")
        .query(Boolean.class)
        .single();
  }

  public Optional<EventInfo> event(long eventId) {
    return jdbc.sql(EVENT_SQL + " WHERE e.id = :id")
        .param("id", eventId)
        .query(EventInfo.class)
        .optional();
  }

  public List<SeatInfo> seats(long eventId) {
    return jdbc.sql(
            """
            SELECT seat_no AS no, section, row_no AS row, col_no AS col, price_cents,
                   CASE WHEN status = 'HELD' AND held_until <= db_now() THEN 'FREE' ELSE status END
                     AS status, version
              FROM seat
             WHERE event_id = :eventId
             ORDER BY seat_no
            """)
        .param("eventId", eventId)
        .query(SeatInfo.class)
        .list();
  }

  /** The part of the seat map that never changes. */
  public List<Section> layout(long eventId) {
    return jdbc.sql(
            """
            SELECT section AS name, min(seat_no) AS first_seat, max(row_no) AS rows,
                   max(col_no) AS cols, min(price_cents) AS price_cents
              FROM seat
             WHERE event_id = :eventId
             GROUP BY section
             ORDER BY min(seat_no)
            """)
        .param("eventId", eventId)
        .query(Section.class)
        .list();
  }

  private static final String EVENT_SQL =
      """
      SELECT e.id, e.name, e.hold_ttl_s AS hold_ttl_seconds, e.pay_ttl_s AS pay_ttl_seconds,
             e.max_ttl_s AS max_ttl_seconds, e.seat_count AS seats, e.closes_at
        FROM event e
      """;
}
