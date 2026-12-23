package dev.doublebook.core.sale;

import dev.doublebook.core.api.Phases;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class GuardedSeatClaimer implements SeatClaimer {

  /** A held seat whose deadline has passed counts as free. */
  private static final String AVAILABLE =
      "(status = 'FREE' OR (status = 'HELD' AND held_until <= db_now()))";

  private final JdbcClient jdbc;

  GuardedSeatClaimer(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Look> look(long eventId, List<Integer> seats, UUID buyerId, String key) {
    return jdbc.sql(
            """
            SELECT e.seat_count, e.closes_at <= db_now() AS closed,
                   ARRAY(SELECT seat_no FROM seat
                          WHERE event_id = e.id AND seat_no IN (:seats) AND NOT %s
                          ORDER BY seat_no) AS taken,
                   EXISTS (SELECT FROM buyer WHERE id = :buyerId)
                     AND NOT EXISTS (SELECT FROM idempotency
                                      WHERE buyer_id = :buyerId AND key = :key)
                     AND NOT EXISTS (SELECT FROM hold
                                      WHERE event_id = e.id AND buyer_id = :buyerId
                                        AND status = 'ACTIVE') AS decisive
              FROM event e
             WHERE e.id = :eventId
            """
                .formatted(AVAILABLE))
        .param("eventId", eventId)
        .param("seats", seats)
        .param("buyerId", buyerId)
        .param("key", key)
        .query((rs, n) ->
            new Look(
                rs.getInt("seat_count"),
                rs.getBoolean("closed"),
                List.of((Integer[]) rs.getArray("taken").getArray()),
                rs.getBoolean("decisive")))
        .optional();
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
    Phases.mark("lock");

    // The guard decides, whatever an earlier read has seen.
    List<Integer> claimed =
        jdbc.sql(
                """
                WITH claimed AS (
                  UPDATE seat
                     SET status = 'HELD', hold_id = :holdId, held_until = :deadline,
                         version = version + 1
                   WHERE event_id = :eventId AND seat_no IN (:seats) AND %s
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
                """
                    .formatted(AVAILABLE))
            .param("eventId", eventId)
            .param("seats", seats)
            .param("holdId", holdId)
            .param("buyerId", buyerId)
            .param("deadline", deadline)
            .query(Integer.class)
            .list();
    Phases.mark("claim");
    return claimed;
  }
}
