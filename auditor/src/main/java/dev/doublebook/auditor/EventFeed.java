package dev.doublebook.auditor;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads the core's event table without skipping rows that commit late. */
final class EventFeed {

  private final JdbcClient jdbc;
  private String cursor = "0";

  EventFeed(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  List<SeatEvent> poll() {
    // Every transaction below this id has finished, so no event below it can still appear.
    String horizon =
        jdbc.sql("SELECT pg_snapshot_xmin(pg_current_snapshot())::text")
            .query(String.class)
            .single();
    List<SeatEvent> events =
        jdbc.sql(
                """
                SELECT id, type, event_id, seat_no, seat_version, hold_id, ticket_id, buyer_id,
                       occurred_at, CAST(data->>'deadline' AS timestamptz) AS deadline
                  FROM domain_event
                 WHERE txid >= CAST(:cursor AS xid8) AND txid < CAST(:horizon AS xid8)
                 ORDER BY txid, id
                """)
            .param("cursor", cursor)
            .param("horizon", horizon)
            .query((rs, n) ->
                new SeatEvent(
                    rs.getLong("id"),
                    rs.getString("type"),
                    rs.getLong("event_id"),
                    rs.getInt("seat_no"),
                    rs.getLong("seat_version"),
                    rs.getObject("hold_id", UUID.class),
                    rs.getObject("ticket_id", UUID.class),
                    rs.getObject("buyer_id", UUID.class),
                    rs.getObject("occurred_at", OffsetDateTime.class),
                    rs.getObject("deadline", OffsetDateTime.class)))
            .list();
    cursor = horizon;
    return events;
  }
}
