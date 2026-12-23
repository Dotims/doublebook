package dev.doublebook.payments;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * @param reference what the merchant calls this payment. For the sale it is the purchase
 * @param event the concert, which the merchant sends along and gets back
 * @param expiresAt when the merchant stops waiting. The provider is told and may ignore it
 */
record Payment(
    String id,
    String reference,
    long event,
    int amountCents,
    String currency,
    @JsonIgnore Card card,
    @JsonIgnore Instant expiresAt,
    Status status,
    int capturedCents,
    int refundedCents) {

  enum Status {
    @JsonProperty("processing")
    PROCESSING,
    @JsonProperty("captured")
    CAPTURED,
    @JsonProperty("failed")
    FAILED,
    @JsonProperty("canceled")
    CANCELED
  }

  /** For a notice that tells an old story. */
  Payment withStatus(Status then) {
    return with(then, 0, 0);
  }

  Payment captured(int cents) {
    return with(Status.CAPTURED, cents, refundedCents);
  }

  Payment ended(Status how) {
    return with(how, capturedCents, refundedCents);
  }

  Payment refunded(int cents) {
    return with(status, capturedCents, refundedCents + cents);
  }

  private Payment with(Status status, int captured, int refunded) {
    return new Payment(
        id, reference, event, amountCents, currency, card, expiresAt, status, captured, refunded);
  }
}
