package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
class GuardedSeatExtender implements SeatExtender {

  private final JdbcClient jdbc;

  GuardedSeatExtender(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public int extend(UUID holdId, UUID buyerId, OffsetDateTime deadline) {
    jdbc.sql("SELECT seat_no FROM seat WHERE hold_id = :holdId ORDER BY seat_no FOR UPDATE")
        .param("holdId", holdId)
        .query(Integer.class)
        .list();

    return jdbc.sql(
            """
            WITH extended AS (
              UPDATE seat
                 SET held_until = :deadline, version = version + 1
               WHERE hold_id = :holdId AND status = 'HELD'
              RETURNING event_id, seat_no, version
            ), logged AS (
              INSERT INTO domain_event
                     (type, event_id, seat_no, seat_version, hold_id, buyer_id, data)
              SELECT 'SEAT_EXTENDED', event_id, seat_no, version, :holdId, :buyerId,
                     jsonb_build_object('deadline', CAST(:deadline AS timestamptz))
                FROM extended
            )
            SELECT count(*) FROM extended
            """)
        .param("holdId", holdId)
        .param("buyerId", buyerId)
        .param("deadline", deadline)
        .query(Integer.class)
        .single();
  }
}
