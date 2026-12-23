package dev.doublebook.core.payment;

import dev.doublebook.core.payment.Payments.Money;
import dev.doublebook.core.payment.Payments.Task;
import dev.doublebook.core.sale.SeatFreer;
import dev.doublebook.core.sale.SeatSeller;
import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Turns what the provider says into tickets or a refund. Every call is 1 transaction, and the
 * result depends on the facts and not on how often or in which order they arrive.
 */
@Component
class Settlement {

  private record Purchase(
      UUID id,
      UUID holdId,
      UUID buyerId,
      long eventId,
      int seats,
      int amountCents,
      String status) {}

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final Payments payments;
  private final SeatSeller seller;
  private final SeatFreer freer;

  Settlement(
      JdbcClient jdbc,
      TransactionTemplate tx,
      Payments payments,
      SeatSeller seller,
      SeatFreer freer) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.payments = payments;
    this.seller = seller;
    this.freer = freer;
  }

  /**
   * @param pause how long to wait before the provider is asked again, if it has to be
   */
  void apply(Task task, Facts facts, Duration pause) {
    tx.executeWithoutResult(status -> {
      Purchase purchase = lock(task.purchaseId());
      payments.note(task, facts.step(), facts.cents());
      Money money = payments.add(purchase.id(), facts);
      String next =
          switch (purchase.status()) {
            case "PENDING" -> settle(status, purchase, facts, money);
            case "PAID" -> "PAID";
            // Also after the purchase was given up: the provider may have taken the money anyway.
            default -> withoutTickets(money);
          };
      if (!next.equals(purchase.status())) {
        move(purchase, next, facts, money);
      }
      if (next.equals("PENDING") || next.equals("REFUND_PENDING")) {
        payments.tryAgain(task, pause);
      } else {
        payments.finish(task);
      }
    });
  }

  private String settle(TransactionStatus status, Purchase purchase, Facts facts, Money money) {
    if (facts.state() == Facts.State.PROCESSING) {
      return "PENDING";
    }
    if (isPaidInFull(purchase, facts, money) && sell(status, purchase)) {
      return "PAID";
    }
    end(purchase);
    return withoutTickets(money);
  }

  private static boolean isPaidInFull(Purchase purchase, Facts facts, Money money) {
    return facts.state() == Facts.State.CAPTURED
        && ProviderClient.CURRENCY.equals(facts.currency())
        && money.capturedCents() == purchase.amountCents()
        && money.refundedCents() == 0;
  }

  private static String withoutTickets(Money money) {
    if (money.capturedCents() == 0) {
      return "FAILED";
    }
    return money.refundedCents() < money.capturedCents() ? "REFUND_PENDING" : "REFUNDED";
  }

  /** All seats of the hold or none. The guard in the seller decides, and it reads no clock. */
  private boolean sell(TransactionStatus status, Purchase purchase) {
    Object beforeTheSale = status.createSavepoint();
    int sold =
        seller
            .sell(purchase.eventId(), purchase.holdId(), purchase.buyerId(), purchase.id())
            .size();
    if (sold != purchase.seats()) {
      status.rollbackToSavepoint(beforeTheSale);
      return false;
    }
    jdbc.sql("UPDATE hold SET status = 'CONVERTED', ended_at = db_now() WHERE id = :id")
        .param("id", purchase.holdId())
        .update();
    return true;
  }

  /** The buyer keeps no seats. Those that somebody else has taken over are left alone. */
  private void end(Purchase purchase) {
    jdbc.sql(
            """
            UPDATE hold
               SET status = CASE WHEN expires_at > t.now THEN 'RELEASED' ELSE 'EXPIRED' END,
                   ended_at = t.now
              FROM (SELECT db_now() AS now) t
             WHERE id = :id AND status = 'ACTIVE'
            """)
        .param("id", purchase.holdId())
        .update();
    freer.free(purchase.holdId(), "NOT_PAID");
  }

  /** Purchase and hold before the seats: checkout, expiry and release lock the hold first too. */
  private Purchase lock(UUID purchaseId) {
    return jdbc.sql(
            """
            SELECT u.id, u.hold_id, u.buyer_id, u.event_id, cardinality(h.seat_nos) AS seats,
                   u.amount_cents, u.status
              FROM purchase u JOIN hold h ON h.id = u.hold_id
             WHERE u.id = :id
               FOR NO KEY UPDATE
            """)
        .param("id", purchaseId)
        .query(Purchase.class)
        .single();
  }

  private void move(Purchase purchase, String next, Facts facts, Money money) {
    jdbc.sql("UPDATE purchase SET status = :status, settled_at = db_now() WHERE id = :id")
        .param("status", next)
        .param("id", purchase.id())
        .update();
    switch (next) {
      case "FAILED" ->
          payments.note(
              purchase.id(), facts.state() == Facts.State.CANCELED ? "CANCELED" : "DECLINED", null);
      case "REFUNDED" -> payments.note(purchase.id(), next, money.refundedCents());
      default -> payments.note(purchase.id(), next, money.capturedCents());
    }
  }
}
