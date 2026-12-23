package dev.doublebook.lab;

import dev.doublebook.core.sale.SeatClaimer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The classic bug: read "free" without a lock, then write without a guard. */
final class NaiveSeatClaimer implements SeatClaimer {

  private final JdbcClient jdbc;

  NaiveSeatClaimer(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Look> look(long eventId, List<Integer> seats, UUID buyerId, String key) {
    return jdbc.sql("SELECT seat_count FROM event WHERE id = :eventId")
        .param("eventId", eventId)
        .query(Integer.class)
        .optional()
        .map(eventSeats -> new Look(eventSeats, false, List.of(), false));
  }

  @Override
  public List<Integer> claim(
      long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline) {
    List<Integer> free =
        jdbc.sql(
                """
                SELECT seat_no FROM seat
                 WHERE event_id = :eventId AND seat_no IN (:seats) AND status = 'FREE'
                """)
            .param("eventId", eventId)
            .param("seats", seats)
            .query(Integer.class)
            .list();
    if (free.size() != seats.size()) {
      return free;
    }
    pause();
    return jdbc.sql(
            """
            WITH claimed AS (
              UPDATE seat
                 SET status = 'HELD', hold_id = :holdId, held_until = :deadline, ticket_id = NULL,
                     version = version + 1
               WHERE event_id = :eventId AND seat_no IN (:seats)
              RETURNING seat_no, version
            ), logged AS (
              INSERT INTO domain_event
                     (type, event_id, seat_no, seat_version, hold_id, buyer_id, data)
              SELECT 'SEAT_HELD', :eventId, seat_no, version, :holdId, :buyerId,
                     jsonb_build_object('deadline', CAST(:deadline AS timestamptz))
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

  /** Stands in for the network between the read and the write. */
  static void pause() {
    try {
      Thread.sleep(30);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
