package dev.doublebook.core.payment;

/**
 * What the provider says about a payment. Facts only ever add up: money that was taken stays taken,
 * and an old answer is older but not wrong.
 *
 * @param id the provider's name for the payment, or null if the provider does not have it
 */
record Facts(String id, State state, int capturedCents, int refundedCents, String currency) {

  enum State {
    PROCESSING,
    CAPTURED,
    FAILED,
    CANCELED
  }

  /** The provider has looked at the order and will not take it. */
  static final Facts REFUSED = new Facts(null, State.FAILED, 0, 0, null);

  /** The order never arrived, and by now nobody wants it any more. */
  static final Facts NEVER_ARRIVED = new Facts(null, State.CANCELED, 0, 0, null);

  /** What the buyer reads about this answer. */
  String step() {
    if (id == null) {
      return state == State.FAILED ? "ANSWER_REFUSED" : "ANSWER_UNKNOWN";
    }
    return "ANSWER_" + (refundedCents > 0 ? "REFUNDED" : state);
  }

  /** The money that the answer is about, if there is any. */
  Integer cents() {
    int cents = refundedCents > 0 ? refundedCents : capturedCents;
    return cents > 0 ? cents : null;
  }
}
