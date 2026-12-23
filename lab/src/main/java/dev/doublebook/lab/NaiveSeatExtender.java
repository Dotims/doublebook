package dev.doublebook.lab;

import dev.doublebook.core.sale.SeatExtender;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Moves the deadline of the seats a hold was once given and never notices that they are gone. */
final class NaiveSeatExtender implements SeatExtender {

  private final JdbcClient jdbc;

  NaiveSeatExtender(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public int extend(UUID holdId, UUID buyerId, OffsetDateTime deadline) {
    return jdbc.sql(
            """
            WITH extended AS (
              UPDATE seat
                 SET held_until = :deadline, version = version + 1
                FROM hold
               WHERE hold.id = :holdId AND seat.event_id = hold.event_id
                 AND seat.seat_no = ANY (hold.seat_nos) AND seat.status = 'HELD'
              RETURNING seat.event_id, seat.seat_no, seat.version
            ), logged AS (
              INSERT INTO domain_event
                     (type, event_id, seat_no, seat_version, hold_id, buyer_id, data)
              SELECT 'SEAT_EXTENDED', event_id, seat_no, version, :holdId, :buyerId,
                     jsonb_build_object('deadline', CAST(:deadline AS timestamptz))
                FROM extended
            )
            SELECT cardinality(seat_nos) FROM hold WHERE id = :holdId
            """)
        .param("holdId", holdId)
        .param("buyerId", buyerId)
        .param("deadline", deadline)
        .query(Integer.class)
        .single();
  }
}
