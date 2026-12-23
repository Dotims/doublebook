package dev.doublebook.core.sale;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class SeatFreer {

  private final JdbcClient jdbc;

  SeatFreer(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Runs inside the caller's transaction, after the hold has ended. Seats the hold no longer owns
   * are left alone.
   */
  public int free(UUID holdId, String reason) {
    jdbc.sql("SELECT seat_no FROM seat WHERE hold_id = :holdId ORDER BY seat_no FOR UPDATE")
        .param("holdId", holdId)
        .query(Integer.class)
        .list();

    return jdbc.sql(
            """
            WITH freed AS (
              UPDATE seat
                 SET status = 'FREE', hold_id = NULL, held_until = NULL, version = version + 1
               WHERE hold_id = :holdId AND status = 'HELD'
              RETURNING event_id, seat_no, version
            ), logged AS (
              INSERT INTO domain_event
                     (type, event_id, seat_no, seat_version, hold_id, buyer_id, occurred_at, data)
              SELECT 'SEAT_FREED', f.event_id, f.seat_no, f.version, h.id, h.buyer_id, h.ended_at,
                     jsonb_build_object('reason', CAST(:reason AS text))
                FROM freed f JOIN hold h ON h.id = :holdId
            )
            SELECT count(*) FROM freed
            """)
        .param("holdId", holdId)
        .param("reason", reason)
        .query(Integer.class)
        .single();
  }
}
