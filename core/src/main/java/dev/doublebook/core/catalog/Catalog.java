package dev.doublebook.core.catalog;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class Catalog {

  public record EventInfo(
      long id, String name, int holdTtlSeconds, int payTtlSeconds, int maxTtlSeconds, int seats) {}

  public record SeatInfo(int no, String section, int row, int col, int priceCents, String status) {}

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

  Catalog(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Seats are numbered 1..n, section by section, row by row. */
  @Transactional
  public long createEvent(String name, Layout layout, int holdTtlSeconds, int basePriceCents) {
    long eventId =
        jdbc.sql(
                """
                INSERT INTO event (name, seat_count, hold_ttl_s, pay_ttl_s, max_ttl_s)
                VALUES (:name, :seats, :holdTtl, :payTtl, :holdTtl + :payTtl)
                RETURNING id
                """)
            .param("name", name)
            .param("seats", layout.seats())
            .param("holdTtl", holdTtlSeconds)
            .param("payTtl", Math.max(1, holdTtlSeconds * 3 / 2))
            .query(Long.class)
            .single();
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
    return eventId;
  }

  public List<EventInfo> events() {
    return jdbc.sql(EVENT_SQL + " ORDER BY e.id").query(EventInfo.class).list();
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
                     AS status
              FROM seat
             WHERE event_id = :eventId
             ORDER BY seat_no
            """)
        .param("eventId", eventId)
        .query(SeatInfo.class)
        .list();
  }

  private static final String EVENT_SQL =
      """
      SELECT e.id, e.name, e.hold_ttl_s AS hold_ttl_seconds, e.pay_ttl_s AS pay_ttl_seconds,
             e.max_ttl_s AS max_ttl_seconds, e.seat_count AS seats
        FROM event e
      """;
}
