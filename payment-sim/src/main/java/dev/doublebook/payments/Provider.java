package dev.doublebook.payments;

import dev.doublebook.payments.Ledger.Entry;
import dev.doublebook.payments.Ledger.Type;
import dev.doublebook.payments.Payment.Status;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The state of every payment. The ledger is written first, and the state can be rebuilt from it.
 */
final class Provider {

  /** What a merchant asks for. */
  record Order(
      String reference,
      long event,
      int amountCents,
      String currency,
      Card card,
      Instant expiresAt) {

    /** Checked here, so nothing incomplete reaches the ledger, which is read at every start. */
    Order {
      if (reference == null || currency == null || card == null || expiresAt == null) {
        throw new IllegalArgumentException("An order names a reference, currency, card and time");
      }
      if (amountCents <= 0) {
        throw new IllegalArgumentException("The amount must be positive");
      }
    }
  }

  /**
   * An answer that was given before is given again word for word, even if the payment has moved on.
   */
  record Answer(Payment payment, boolean repeated) {}

  static final class Refusal extends RuntimeException {
    final int status;
    final String code;

    Refusal(int status, String code, String message) {
      super(message);
      this.status = status;
      this.code = code;
    }
  }

  private record Request(Object body, Payment answer) {}

  private static final Duration SLOW = Duration.ofSeconds(2);

  private final Ledger ledger;
  private final Notices notices;
  private final Map<String, Payment> payments = new HashMap<>();
  private final Map<String, String> byReference = new HashMap<>();
  private final Map<String, Request> requests = new HashMap<>();

  Provider(Ledger ledger, Notices notices) {
    this.ledger = ledger;
    this.notices = notices;
    ledger.all().forEach(this::restore);
    payments.values().stream().filter(p -> p.status() == Status.PROCESSING).forEach(this::resume);
  }

  private void restore(Entry entry) {
    Payment before = payments.get(entry.payment());
    Payment after =
        switch (entry.type()) {
          case CREATED ->
              new Payment(
                  entry.payment(),
                  entry.reference(),
                  entry.event(),
                  entry.amountCents(),
                  entry.currency(),
                  entry.card(),
                  entry.expiresAt(),
                  Status.PROCESSING,
                  0,
                  0);
          case CAPTURED -> before.captured(entry.amountCents());
          case FAILED -> before.ended(Status.FAILED);
          case CANCELED -> before.ended(Status.CANCELED);
          case REFUNDED -> before.refunded(entry.amountCents());
        };
    payments.put(after.id(), after);
    byReference.put(after.reference(), after.id());
    if (entry.key() != null) {
      Object body = entry.type() == Type.CREATED ? order(after) : entry.amountCents();
      requests.put(entry.key(), new Request(body, after));
    }
  }

  private static Order order(Payment p) {
    return new Order(
        p.reference(), p.event(), p.amountCents(), p.currency(), p.card(), p.expiresAt());
  }

  synchronized Answer create(String key, Order order) {
    Payment earlier = earlier(key, order);
    if (earlier != null) {
      return new Answer(earlier, true);
    }
    if (byReference.containsKey(order.reference())) {
      throw new Refusal(409, "REFERENCE_USED", "There is a payment with this reference already");
    }
    Payment payment =
        new Payment(
            "pay_" + UUID.randomUUID().toString().replace("-", ""),
            order.reference(),
            order.event(),
            order.amountCents(),
            order.currency(),
            order.card(),
            order.expiresAt(),
            Status.PROCESSING,
            0,
            0);
    ledger.add(Type.CREATED, payment, payment.amountCents(), key);
    payments.put(payment.id(), payment);
    byReference.put(payment.reference(), payment.id());
    switch (payment.card()) {
      case OK, REPEATS, HANGS, ERRORS, UNDERPAYS -> payment = capture(payment.id());
      case DECLINED -> payment = end(payment.id(), Status.FAILED);
      case SLOW, SILENT, REORDERS, LATE -> resume(payment);
    }
    requests.put(key, new Request(order, payment));
    return new Answer(payment, false);
  }

  /** Also after a restart: what was still open goes on. */
  private void resume(Payment payment) {
    Duration wait =
        payment.card() == Card.LATE
            ? Duration.between(Instant.now(), payment.expiresAt()).plusSeconds(1)
            : SLOW;
    Thread.ofVirtual()
        .start(() -> {
          try {
            Thread.sleep(wait.isNegative() ? Duration.ZERO : wait);
            capture(payment.id());
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
  }

  private synchronized Payment capture(String id) {
    Payment payment = payments.get(id);
    if (payment.status() != Status.PROCESSING) {
      return payment;
    }
    int cents = payment.amountCents() / (payment.card() == Card.UNDERPAYS ? 2 : 1);
    return change(Type.CAPTURED, payment.captured(cents), cents, null);
  }

  private synchronized Payment end(String id, Status how) {
    Payment payment = payments.get(id);
    if (payment.status() != Status.PROCESSING) {
      return payment;
    }
    Type type = how == Status.FAILED ? Type.FAILED : Type.CANCELED;
    return change(type, payment.ended(how), payment.amountCents(), null);
  }

  /** Whoever was first wins: a payment that has been taken stays taken. */
  Payment cancel(String id) {
    Payment payment = find(id);
    return payment.card() == Card.LATE ? payment : end(id, Status.CANCELED);
  }

  synchronized Answer refund(String key, String id, int cents) {
    Payment earlier = earlier(key, cents);
    if (earlier != null) {
      return new Answer(earlier, true);
    }
    Payment payment = find(id);
    if (cents <= 0 || cents > payment.capturedCents() - payment.refundedCents()) {
      throw new Refusal(409, "NOTHING_TO_REFUND", "That is more than what was taken");
    }
    Payment refunded = change(Type.REFUNDED, payment.refunded(cents), cents, key);
    requests.put(key, new Request(cents, refunded));
    return new Answer(refunded, false);
  }

  private Payment change(Type type, Payment payment, int cents, String key) {
    ledger.add(type, payment, cents, key);
    payments.put(payment.id(), payment);
    notices.about(type, payment);
    return payment;
  }

  private Payment earlier(String key, Object body) {
    Request earlier = requests.get(key);
    if (earlier != null && !earlier.body().equals(body)) {
      throw new Refusal(422, "IDEMPOTENCY_KEY_REUSED", "This key was used for another request");
    }
    return earlier == null ? null : earlier.answer();
  }

  synchronized Payment find(String id) {
    Payment payment = payments.get(id);
    if (payment == null) {
      throw new Refusal(404, "PAYMENT_NOT_FOUND", "No such payment");
    }
    return payment;
  }

  synchronized List<Payment> byReference(String reference) {
    String id = byReference.get(reference);
    return id == null ? List.of() : List.of(payments.get(id));
  }
}
