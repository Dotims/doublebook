package dev.doublebook.core.sale;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.Outcome;
import dev.doublebook.core.sale.SaleViews.PurchaseView;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CheckoutService {

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final Idempotency idempotency;
  private final SeatSeller seller;
  private final SaleQueries queries;

  CheckoutService(
      JdbcClient jdbc,
      TransactionTemplate tx,
      Idempotency idempotency,
      SeatSeller seller,
      SaleQueries queries) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.idempotency = idempotency;
    this.seller = seller;
    this.queries = queries;
  }

  /** Stage 1 treats the payment as captured at once. Stage 3 moves settlement behind a webhook. */
  public Outcome<PurchaseView> checkout(UUID buyerId, UUID holdId, String key) {
    return tx.execute(status -> {
      Optional<UUID> earlier = idempotency.begin(buyerId, key, "CHECKOUT", holdId.toString());
      if (earlier.isPresent()) {
        return new Outcome<>(queries.purchase(earlier.get(), buyerId).orElseThrow(), true);
      }

      // The hold row is locked first, then its seats, the same order as release and expiry.
      HoldView hold =
          jdbc.sql(
                  """
                  SELECT id, event_id, seat_nos, status, expires_at, db_now() AS server_time
                    FROM hold
                   WHERE id = :holdId AND buyer_id = :buyerId
                     FOR UPDATE
                  """)
              .param("holdId", holdId)
              .param("buyerId", buyerId)
              .query(SaleQueries::holdView)
              .optional()
              .orElseThrow(
                  () -> new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "No such hold"));
      if (hold.status().equals("CONVERTED")) {
        throw new ApiException(
            HttpStatus.CONFLICT, "HOLD_CHECKED_OUT", "This hold has already been checked out");
      }
      if (!hold.status().equals("ACTIVE")) {
        throw holdLost();
      }

      UUID purchaseId =
          jdbc.sql(
                  """
                  INSERT INTO purchase (id, hold_id, buyer_id, event_id, amount_cents, status)
                  SELECT uuidv7(), :holdId, :buyerId, :eventId, sum(price_cents), 'PENDING'
                    FROM seat
                   WHERE event_id = :eventId AND seat_no IN (:seats)
                  RETURNING id
                  """)
              .param("holdId", holdId)
              .param("buyerId", buyerId)
              .param("eventId", hold.eventId())
              .param("seats", hold.seats())
              .query(UUID.class)
              .single();

      List<SeatSeller.IssuedTicket> tickets =
          seller.sell(hold.eventId(), holdId, buyerId, purchaseId);
      if (tickets.size() != hold.seats().size()) {
        throw holdLost();
      }

      jdbc.sql("UPDATE hold SET status = 'CONVERTED', ended_at = db_now() WHERE id = :holdId")
          .param("holdId", holdId)
          .update();
      jdbc.sql("UPDATE purchase SET status = 'PAID', settled_at = db_now() WHERE id = :id")
          .param("id", purchaseId)
          .update();
      idempotency.complete(buyerId, key, purchaseId);
      return new Outcome<>(queries.purchase(purchaseId, buyerId).orElseThrow(), false);
    });
  }

  private static ApiException holdLost() {
    return new ApiException(
        HttpStatus.CONFLICT, "HOLD_LOST", "The hold has ended and its seats are gone");
  }
}
