package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class GuardedSeatClaimer implements SeatClaimer {

  private final JdbcClient jdbc;

  GuardedSeatClaimer(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public List<Integer> claim(
      long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline) {
    // Row locks in ascending seat order, so overlapping holds queue up instead of deadlocking.
    jdbc.sql(
            """
            SELECT seat_no
              FROM seat
             WHERE event_id = :eventId AND seat_no IN (:seats)
             ORDER BY seat_no
               FOR UPDATE
            """)
        .param("eventId", eventId)
        .param("seats", seats)
        .query(Integer.class)
        .list();

    // The guard decides. A held seat whose deadline has passed counts as free.
    return jdbc.sql(
            """
            WITH claimed AS (
              UPDATE seat
                 SET status = 'HELD', hold_id = :holdId, held_until = :deadline,
                     version = version + 1
               WHERE event_id = :eventId AND seat_no IN (:seats)
                 AND (status = 'FREE' OR (status = 'HELD' AND held_until <= db_now()))
              RETURNING seat_no, version, old.hold_id AS previous_hold
            ), logged AS (
              INSERT INTO domain_event
                     (type, event_id, seat_no, seat_version, hold_id, buyer_id, data)
              SELECT 'SEAT_HELD', :eventId, seat_no, version, :holdId, :buyerId,
                     jsonb_build_object('deadline', CAST(:deadline AS timestamptz),
                                        'previousHold', previous_hold)
                FROM claimed
            )
            SELECT seat_no FROM claimed ORDER BY seat_no
            """)
        .param("eventId", eventId)
        .param("seats", seats)
        .param("holdId", holdId)
        .param("buyerId", buyerId)
        .param("deadline", deadline)
        .query(Integer.class)
        .list();
  }
}
