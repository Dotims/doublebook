package dev.doublebook.lab;

import dev.doublebook.core.sale.SeatSeller;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Sells whatever the hold was once given, without checking that it still owns the seats. */
final class NaiveSeatSeller implements SeatSeller {

  private final JdbcClient jdbc;

  NaiveSeatSeller(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public List<IssuedTicket> sell(long eventId, UUID holdId, UUID buyerId, UUID purchaseId) {
    return jdbc.sql(
            """
            WITH sold AS (
              UPDATE seat
                 SET status = 'SOLD', ticket_id = uuidv7(), hold_id = NULL, held_until = NULL,
                     version = version + 1
               WHERE event_id = :eventId
                 AND seat_no = ANY (SELECT unnest(seat_nos) FROM hold WHERE id = :holdId)
              RETURNING seat_no, version, ticket_id
            ), issued AS (
              INSERT INTO ticket (id, event_id, seat_no, buyer_id, purchase_id, status, issued_at)
              SELECT ticket_id, :eventId, seat_no, :buyerId, :purchaseId, 'VALID', db_now()
                FROM sold
            ), logged AS (
              INSERT INTO domain_event
                     (type, event_id, seat_no, seat_version, hold_id, ticket_id, purchase_id,
                      buyer_id)
              SELECT 'SEAT_SOLD', :eventId, seat_no, version, :holdId, ticket_id, :purchaseId,
                     :buyerId
                FROM sold
            )
            SELECT seat_no, ticket_id FROM sold ORDER BY seat_no
            """)
        .param("eventId", eventId)
        .param("holdId", holdId)
        .param("buyerId", buyerId)
        .param("purchaseId", purchaseId)
        .query(IssuedTicket.class)
        .list();
  }
}
