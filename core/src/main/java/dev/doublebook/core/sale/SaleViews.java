package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

public final class SaleViews {

  private SaleViews() {}

  /**
   * @param purchaseId null until the buyer has checked out. A page that was loaded again finds its
   *     payment here
   */
  public record HoldView(
      UUID holdId,
      long eventId,
      List<Integer> seats,
      String status,
      OffsetDateTime expiresAt,
      OffsetDateTime serverTime,
      UUID purchaseId) {}

  public record TicketView(UUID ticketId, long eventId, int seatNo, String status) {}

  /** A result plus whether it came from an earlier request with the same idempotency key. */
  public record Outcome<T>(T body, boolean replayed) {

    public ResponseEntity<T> toResponse() {
      return replayed
          ? ResponseEntity.ok().header("Idempotent-Replay", "true").body(body)
          : ResponseEntity.status(HttpStatus.CREATED).body(body);
    }
  }
}
