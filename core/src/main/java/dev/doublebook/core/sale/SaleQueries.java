package dev.doublebook.core.sale;

import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.PurchaseView;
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
            SELECT id, event_id, seat_nos, status, expires_at, db_now() AS server_time
              FROM hold
             WHERE id = :holdId AND buyer_id = :buyerId
            """)
        .param("holdId", holdId)
        .param("buyerId", buyerId)
        .query(SaleQueries::holdView)
        .optional();
  }

  Optional<PurchaseView> purchase(UUID purchaseId, UUID buyerId) {
    List<TicketView> tickets =
        jdbc.sql(
                """
                SELECT id AS ticket_id, event_id, seat_no, status
                  FROM ticket
                 WHERE purchase_id = :purchaseId AND buyer_id = :buyerId
                 ORDER BY seat_no
                """)
            .param("purchaseId", purchaseId)
            .param("buyerId", buyerId)
            .query(TicketView.class)
            .list();
    return jdbc.sql(
            """
            SELECT id, hold_id, status, amount_cents
              FROM purchase
             WHERE id = :purchaseId AND buyer_id = :buyerId
            """)
        .param("purchaseId", purchaseId)
        .param("buyerId", buyerId)
        .query((rs, n) ->
            new PurchaseView(
                rs.getObject("id", UUID.class),
                rs.getObject("hold_id", UUID.class),
                rs.getString("status"),
                rs.getInt("amount_cents"),
                tickets))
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
        rs.getObject("server_time", OffsetDateTime.class));
  }
}
