package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class SaleViews {

  private SaleViews() {}

  public record HoldView(
      UUID holdId,
      long eventId,
      List<Integer> seats,
      String status,
      OffsetDateTime expiresAt,
      OffsetDateTime serverTime) {}

  public record TicketView(UUID ticketId, long eventId, int seatNo, String status) {}

  public record PurchaseView(
      UUID purchaseId, UUID holdId, String status, int amountCents, List<TicketView> tickets) {}

  /** A result plus whether it came from an earlier request with the same idempotency key. */
  public record Outcome<T>(T body, boolean replayed) {}
}
