package dev.doublebook.core.payment;

import dev.doublebook.core.payment.PurchaseView.Step;
import dev.doublebook.core.sale.SaleViews.TicketView;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PurchaseQueries {

  private final JdbcClient jdbc;

  PurchaseQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** From 1 snapshot, so the status, the tickets and the history belong together. */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Optional<PurchaseView> purchase(UUID purchaseId, UUID buyerId) {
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
                tickets(purchaseId),
                history(purchaseId)))
        .optional();
  }

  private List<TicketView> tickets(UUID purchaseId) {
    return jdbc.sql(
            """
            SELECT id AS ticket_id, event_id, seat_no, status
              FROM ticket
             WHERE purchase_id = :purchaseId
             ORDER BY seat_no
            """)
        .param("purchaseId", purchaseId)
        .query(TicketView.class)
        .list();
  }

  private List<Step> history(UUID purchaseId) {
    return jdbc.sql(
            """
            SELECT at, what, cents, times, request
              FROM payment_step
             WHERE purchase_id = :purchaseId
             ORDER BY at, key
            """)
        .param("purchaseId", purchaseId)
        .query(Step.class)
        .list();
  }
}
