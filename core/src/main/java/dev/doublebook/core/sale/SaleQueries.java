package dev.doublebook.core.sale;

import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.TicketView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class SaleQueries {

  private final JdbcClient jdbc;

  SaleQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The owner is part of the predicate, so another buyer's hold looks like a missing one. */
  Optional<HoldView> hold(UUID holdId, UUID buyerId) {
    return jdbc.sql(
            """
            SELECT h.id, h.event_id, h.seat_nos, h.status, h.expires_at,
                   db_now() AS server_time, p.id AS purchase_id
              FROM hold h LEFT JOIN purchase p ON p.hold_id = h.id
             WHERE h.id = :holdId AND h.buyer_id = :buyerId
            """)
        .param("holdId", holdId)
        .param("buyerId", buyerId)
        .query(SaleQueries::holdView)
        .optional();
  }

  List<TicketView> tickets(UUID buyerId) {
    return jdbc.sql(
            """
            SELECT id AS ticket_id, event_id, seat_no, status
              FROM ticket
             WHERE buyer_id = :buyerId
             ORDER BY issued_at, seat_no
            """)
        .param("buyerId", buyerId)
        .query(TicketView.class)
        .list();
  }

  static HoldView holdView(ResultSet rs, int rowNum) throws SQLException {
    Integer[] seats = (Integer[]) rs.getArray("seat_nos").getArray();
    return new HoldView(
        rs.getObject("id", UUID.class),
        rs.getLong("event_id"),
        Arrays.asList(seats),
        rs.getString("status"),
        rs.getObject("expires_at", OffsetDateTime.class),
        rs.getObject("server_time", OffsetDateTime.class),
        rs.getObject("purchase_id", UUID.class));
  }
}
