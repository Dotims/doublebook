package dev.doublebook.core.payment;

import dev.doublebook.core.sale.SaleViews.TicketView;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * @param status PENDING until the provider has decided, then PAID or FAILED. REFUND_PENDING and
 *     REFUNDED if money was taken and the seats cannot be given for it
 */
public record PurchaseView(
    UUID purchaseId,
    UUID holdId,
    String status,
    int amountCents,
    List<TicketView> tickets,
    List<Step> history) {

  /**
   * @param what ANSWER_ for what the provider says when it is asked, NOTICE_ for what it reports by
   *     itself, and otherwise what the sale makes of it
   * @param cents the money this step is about, if there is any
   * @param times how often it has happened. A provider may send the same notice again and again
   * @param request which request to the provider this is about, counted from 1, if it is about one.
   *     The first one may still be waiting when the second one is answered
   */
  public record Step(OffsetDateTime at, String what, Integer cents, int times, Integer request) {}
}
