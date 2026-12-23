package dev.doublebook.auditor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads the core's event table without skipping rows that commit late. */
final class EventFeed {

  private record Row(String txid, SeatEvent event) {}

  private final JdbcClient jdbc;
  private final int pageSize;
  private String lastTxid = "0";
  private long lastId;
  private volatile Duration lag = Duration.ZERO;

  EventFeed(JdbcClient jdbc, int pageSize) {
    this.jdbc = jdbc;
    this.pageSize = pageSize;
  }

  /** Passes on every event that has become safe to read, one page at a time. */
  void poll(Consumer<List<SeatEvent>> reader) {
    // Every transaction below this id has finished, so no event below it can still appear.
    String horizon =
        jdbc.sql("SELECT pg_snapshot_xmin(pg_current_snapshot())::text")
            .query(String.class)
            .single();
    List<Row> page = page(horizon);
    while (!page.isEmpty()) {
      Row last = page.getLast();
      lastTxid = last.txid();
      lastId = last.event().id();
      reader.accept(page.stream().map(Row::event).toList());
      page = page.size() < pageSize ? List.of() : page(horizon);
    }
    lag = lagBehind(horizon);
  }

  /** Age of the oldest committed event that an open transaction still keeps above the horizon. */
  Duration lag() {
    return lag;
  }

  private List<Row> page(String horizon) {
    return jdbc.sql(
            """
            SELECT d.txid::text AS txid, d.id, d.type, d.event_id, d.seat_no, d.seat_version,
                   d.hold_id, d.ticket_id, d.buyer_id, d.occurred_at,
                   CAST(d.data->>'deadline' AS timestamptz) AS deadline, e.max_ttl_s, e.cool_ttl_s
              FROM domain_event d
              LEFT JOIN event e ON e.id = d.event_id
             WHERE (d.txid, d.id) > (CAST(:lastTxid AS xid8), :lastId)
               AND d.txid < CAST(:horizon AS xid8)
             ORDER BY d.txid, d.id
             LIMIT :pageSize
            """)
        .param("lastTxid", lastTxid)
        .param("lastId", lastId)
        .param("horizon", horizon)
        .param("pageSize", pageSize)
        .query(EventFeed::row)
        .list();
  }

  private static Row row(ResultSet rs, int n) throws SQLException {
    return new Row(
        rs.getString("txid"),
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
            rs.getObject("deadline", OffsetDateTime.class),
            seconds(rs.getObject("max_ttl_s", Integer.class)),
            seconds(rs.getObject("cool_ttl_s", Integer.class))));
  }

  private static Duration seconds(Integer seconds) {
    return seconds == null ? null : Duration.ofSeconds(seconds);
  }

  private Duration lagBehind(String horizon) {
    Double seconds =
        jdbc.sql(
                """
                SELECT CAST(COALESCE(EXTRACT(EPOCH FROM clock_timestamp() - min(occurred_at)), 0)
                         AS double precision)
                  FROM domain_event
                 WHERE txid >= CAST(:horizon AS xid8)
                """)
            .param("horizon", horizon)
            .query(Double.class)
            .single();
    return Duration.ofMillis(Math.round(Math.max(0, seconds) * 1000));
  }
}
