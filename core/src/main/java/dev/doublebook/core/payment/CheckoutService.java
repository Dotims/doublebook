package dev.doublebook.core.payment;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.sale.Idempotency;
import dev.doublebook.core.sale.SaleViews.Outcome;
import dev.doublebook.core.sale.SeatExtender;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CheckoutService {

  private record Extended(long eventId, List<Integer> seats, OffsetDateTime deadline) {}

  private record Priced(UUID id, int amountCents) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final Idempotency idempotency;
  private final SeatExtender extender;
  private final Payments payments;
  private final PaymentDriver driver;
  private final PurchaseQueries queries;

  CheckoutService(
      JdbcClient jdbc,
      TransactionTemplate tx,
      Idempotency idempotency,
      SeatExtender extender,
      Payments payments,
      PaymentDriver driver,
      PurchaseQueries queries) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.idempotency = idempotency;
    this.extender = extender;
    this.payments = payments;
    this.driver = driver;
    this.queries = queries;
  }

  /**
   * Fixes the price and gives the buyer more time, once. Then it asks for the money, and by then no
   * transaction is open. If the provider needs longer than one request, the answer is a purchase
   * that is still pending.
   */
  public Outcome<PurchaseView> checkout(UUID buyerId, UUID holdId, String card, String key) {
    Outcome<UUID> purchase = begin(buyerId, holdId, card, key);
    if (!purchase.replayed()) {
      driver.firstTry(purchase.body());
    }
    return new Outcome<>(
        queries.purchase(purchase.body(), buyerId).orElseThrow(), purchase.replayed());
  }

  /** If this process dies right after it, the driver goes on from here. */
  Outcome<UUID> begin(UUID buyerId, UUID holdId, String card, String key) {
    return tx.execute(status -> insert(buyerId, holdId, card, key));
  }

  private Outcome<UUID> insert(UUID buyerId, UUID holdId, String card, String key) {
    Optional<UUID> earlier =
        idempotency.begin(buyerId, key, "CHECKOUT", holdId.toString() + "|" + card);
    if (earlier.isPresent()) {
      return new Outcome<>(earlier.get(), true);
    }

    // The hold row is locked first, then its seats, the same order as release and expiry.
    Extended hold =
        jdbc.sql(
                """
                UPDATE hold h
                   SET extended = true,
                       expires_at = LEAST(h.expires_at + make_interval(secs => e.pay_ttl_s),
                                          h.created_at + make_interval(secs => e.max_ttl_s))
                  FROM event e
                 WHERE h.id = :holdId AND h.buyer_id = :buyerId AND e.id = h.event_id
                   AND h.status = 'ACTIVE' AND NOT h.extended
                RETURNING h.event_id, h.seat_nos, h.expires_at
                """)
            .param("holdId", holdId)
            .param("buyerId", buyerId)
            .query((rs, n) ->
                new Extended(
                    rs.getLong("event_id"),
                    List.of((Integer[]) rs.getArray("seat_nos").getArray()),
                    rs.getObject("expires_at", OffsetDateTime.class)))
            .optional()
            .orElseThrow(() -> refusal(buyerId, holdId));
    if (extender.extend(holdId, buyerId, hold.deadline()) != hold.seats().size()) {
      throw holdLost();
    }

    Priced purchase =
        jdbc.sql(
                """
                INSERT INTO purchase (id, hold_id, buyer_id, event_id, amount_cents, status)
                SELECT uuidv7(), :holdId, :buyerId, :eventId, sum(price_cents), 'PENDING'
                  FROM seat
                 WHERE event_id = :eventId AND seat_no IN (:seats)
                RETURNING id, amount_cents
                """)
            .param("holdId", holdId)
            .param("buyerId", buyerId)
            .param("eventId", hold.eventId())
            .param("seats", hold.seats())
            .query(Priced.class)
            .single();
    payments.open(purchase.id(), card, purchase.amountCents());
    idempotency.complete(buyerId, key, purchase.id());
    return new Outcome<>(purchase.id(), false);
  }

  private ApiException refusal(UUID buyerId, UUID holdId) {
    boolean checkedOut =
        jdbc.sql("SELECT extended FROM hold WHERE id = :holdId AND buyer_id = :buyerId")
            .param("holdId", holdId)
            .param("buyerId", buyerId)
            .query(Boolean.class)
            .optional()
            .orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "No such hold"));
    return checkedOut
        ? new ApiException(
            HttpStatus.CONFLICT, "HOLD_CHECKED_OUT", "This hold has already been checked out")
        : holdLost();
  }

  private static ApiException holdLost() {
    return new ApiException(
        HttpStatus.CONFLICT, "HOLD_LOST", "The hold has ended and its seats are gone");
  }
}
