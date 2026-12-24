package dev.doublebook.core.payment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The rules of docs/spec/invariants.md for one step after the other. This class knows neither SQL
 * nor transactions. A hold has the number of the request that made it.
 */
final class SaleModel {

  static final int SEATS = 3;
  static final int PRICE = 5000;
  static final int HOLD = 60;
  static final int PAY = 90;
  static final int COOL = 30;

  sealed interface Step {}

  /**
   * @param request the idempotency key. A request that is repeated has the same one
   */
  record Hold(int request, int buyer, List<Integer> seats) implements Step {}

  record Release(int hold) implements Step {}

  record Checkout(int request, int hold) implements Step {}

  /** The provider has answered a question about the purchase of this hold. */
  record Answer(int hold, Says says) implements Step {}

  /** The cleanup job runs. */
  record Reap() implements Step {}

  record Wait(int seconds) implements Step {}

  /** Anything a provider may say, even if it does not fit what it said before. */
  enum Says {
    NOT_YET(Facts.State.PROCESSING, 0, 0, "EUR"),
    TOOK_ALL(Facts.State.CAPTURED, 2, 0, "EUR"),
    TOOK_HALF(Facts.State.CAPTURED, 1, 0, "EUR"),
    TOOK_DOLLARS(Facts.State.CAPTURED, 2, 0, "USD"),
    GAVE_ALL_BACK(Facts.State.CAPTURED, 2, 2, "EUR"),
    GAVE_HALF_BACK(Facts.State.CAPTURED, 2, 1, "EUR"),
    DECLINED(Facts.State.FAILED, 0, 0, "EUR"),
    STOPPED(Facts.State.CANCELED, 0, 0, "EUR");

    private final Facts.State state;
    private final int halvesTaken;
    private final int halvesReturned;
    private final String currency;

    Says(Facts.State state, int halvesTaken, int halvesReturned, String currency) {
      this.state = state;
      this.halvesTaken = halvesTaken;
      this.halvesReturned = halvesReturned;
      this.currency = currency;
    }

    Facts about(int price) {
      return new Facts(
          "pay_model", state, halvesTaken * price / 2, halvesReturned * price / 2, currency);
    }
  }

  /** A hold and the purchase that may have come of it. */
  private static final class Claim {
    private final int buyer;
    private final List<Integer> seats;
    private int deadline;
    private String status = "ACTIVE";
    private String purchase = "none";
    private int checkout;
    private int captured;
    private int refunded;

    Claim(int buyer, List<Integer> seats, int deadline) {
      this.buyer = buyer;
      this.seats = seats;
      this.deadline = deadline;
    }

    Claim(Claim other) {
      this(other.buyer, other.seats, other.deadline);
      status = other.status;
      purchase = other.purchase;
      checkout = other.checkout;
      captured = other.captured;
      refunded = other.refunded;
    }

    boolean isActive() {
      return status.equals("ACTIVE");
    }

    boolean isPaid() {
      return purchase.equals("PAID");
    }

    int price() {
      return seats.size() * PRICE;
    }
  }

  private final Map<Integer, Claim> claims = new TreeMap<>();
  private final Map<Integer, Integer> owners = new TreeMap<>();
  private int now;

  SaleModel() {}

  SaleModel(SaleModel other) {
    other.claims.forEach((number, claim) -> claims.put(number, new Claim(claim)));
    owners.putAll(other.owners);
    now = other.now;
  }

  Set<Integer> holds() {
    return claims.keySet();
  }

  /** In how many seconds holds end, and the pauses after them. */
  List<Integer> ends() {
    return claims.values().stream()
        .filter(claim -> claim.isActive() || claim.status.equals("EXPIRED"))
        .map(claim -> claim.deadline + (claim.isActive() ? 0 : COOL) - now)
        .filter(seconds -> seconds > 0)
        .toList();
  }

  /** Whether there is anything that this step could do. */
  boolean knows(Step step) {
    return switch (step) {
      case Release release -> claims.containsKey(release.hold());
      case Checkout checkout -> claims.containsKey(checkout.hold());
      case Answer answer ->
          claims.containsKey(answer.hold()) && !claims.get(answer.hold()).purchase.equals("none");
      case Hold hold -> true;
      case Reap reap -> !expired().isEmpty();
      case Wait wait -> true;
    };
  }

  /**
   * Takes the step and says what the answer has to be. If two refusals are true, both are right.
   */
  Set<String> does(Step step) {
    return switch (step) {
      case Hold hold -> hold(hold);
      case Release release -> Set.of(release(release.hold(), claims.get(release.hold())));
      case Checkout checkout -> Set.of(checkout(checkout, claims.get(checkout.hold())));
      case Answer answer -> {
        Claim claim = claims.get(answer.hold());
        yield Set.of(answer(answer.hold(), claim, answer.says().about(claim.price())));
      }
      case Reap reap -> {
        List.copyOf(expired()).forEach(this::expire);
        yield Set.of("ok");
      }
      case Wait wait -> {
        now += wait.seconds();
        yield Set.of("ok");
      }
    };
  }

  private Set<String> hold(Hold hold) {
    if (claims.containsKey(hold.request())) {
      return Set.of("ok");
    }
    List<Claim> own = claims.values().stream().filter(c -> c.buyer == hold.buyer()).toList();
    if (own.stream().anyMatch(Claim::isActive)) {
      return Set.of("HOLD_LIMIT");
    }
    Set<String> refusals = new TreeSet<>();
    if (hold.seats().stream().anyMatch(this::isTaken)) {
      refusals.add("SEATS_TAKEN");
    }
    if (own.stream()
        .anyMatch(old ->
            old.status.equals("EXPIRED")
                && old.deadline > now - COOL
                && !Collections.disjoint(old.seats, hold.seats()))) {
      refusals.add("COOLDOWN");
    }
    if (!refusals.isEmpty()) {
      return refusals;
    }
    claims.put(hold.request(), new Claim(hold.buyer(), hold.seats(), now + HOLD));
    hold.seats().forEach(seat -> owners.put(seat, hold.request()));
    return Set.of("ok");
  }

  private boolean isTaken(int seat) {
    Claim owner = claims.get(owners.getOrDefault(seat, -1));
    return owner != null && (owner.isPaid() || owner.deadline > now);
  }

  private String release(int number, Claim claim) {
    if (!claim.isActive()) {
      return "HOLD_NOT_FOUND";
    }
    if (!claim.purchase.equals("none")) {
      return "HOLD_CHECKED_OUT";
    }
    if (claim.deadline <= now) {
      return "HOLD_NOT_FOUND";
    }
    end(number, "RELEASED");
    return "ok";
  }

  private String checkout(Checkout checkout, Claim claim) {
    if (!claim.purchase.equals("none")) {
      return claim.checkout == checkout.request() ? "ok" : "HOLD_CHECKED_OUT";
    }
    if (!claim.isActive() || !ownsItsSeats(checkout.hold())) {
      return "HOLD_LOST";
    }
    claim.deadline += PAY;
    claim.purchase = "PENDING";
    claim.checkout = checkout.request();
    return "ok";
  }

  private String answer(int number, Claim claim, Facts facts) {
    claim.captured = Math.max(claim.captured, facts.capturedCents());
    claim.refunded = Math.max(claim.refunded, facts.refundedCents());
    boolean open = claim.purchase.equals("PENDING");
    if (claim.isPaid() || open && facts.state() == Facts.State.PROCESSING) {
      return "ok";
    }
    boolean paidInFull =
        facts.state() == Facts.State.CAPTURED
            && facts.currency().equals("EUR")
            && claim.captured == claim.price()
            && claim.refunded == 0;
    if (open && paidInFull && ownsItsSeats(number)) {
      claim.purchase = "PAID";
      claim.status = "CONVERTED";
      return "ok";
    }
    if (open) {
      end(number, claim.deadline > now ? "RELEASED" : "EXPIRED");
    }
    if (claim.captured == 0) {
      claim.purchase = "FAILED";
    } else {
      claim.purchase = claim.refunded < claim.captured ? "REFUND_PENDING" : "REFUNDED";
    }
    return "ok";
  }

  /** Holds that the cleanup job has to end. */
  List<Integer> expired() {
    return claims.entrySet().stream()
        .filter(claim -> claim.getValue().isActive() && claim.getValue().deadline <= now)
        .map(Map.Entry::getKey)
        .toList();
  }

  void expire(int hold) {
    end(hold, "EXPIRED");
  }

  private void end(int number, String status) {
    Claim claim = claims.get(number);
    if (claim.isActive()) {
      claim.status = status;
    }
    owners.values().removeIf(owner -> owner == number);
  }

  private boolean ownsItsSeats(int number) {
    return claims.get(number).seats.stream()
        .allMatch(seat -> owners.getOrDefault(seat, -1) == number);
  }

  /** What the tables have to say now. */
  List<String> state() {
    List<String> lines = new ArrayList<>();
    for (int seat = 1; seat <= SEATS; seat++) {
      Integer number = owners.get(seat);
      Claim owner = number == null ? null : claims.get(number);
      if (owner == null) {
        lines.add(seat(seat, "FREE", null, null));
      } else if (owner.isPaid()) {
        lines.add(seat(seat, "SOLD", null, null));
      } else {
        lines.add(seat(seat, "HELD", number, owner.deadline));
      }
    }
    claims.forEach((number, c) ->
        lines.add(
            hold(
                number,
                c.status,
                c.deadline,
                c.purchase,
                c.captured,
                c.refunded,
                c.isPaid() ? c.seats.size() : 0)));
    return lines;
  }

  static String seat(int seat, String status, Integer hold, Integer deadline) {
    return hold == null
        ? "seat %d is %s".formatted(seat, status)
        : "seat %d is %s by hold %d until %d".formatted(seat, status, hold, deadline);
  }

  static String hold(
      int number,
      String status,
      int deadline,
      String purchase,
      int captured,
      int refunded,
      int tickets) {
    return "hold %d is %s until %d, purchase %s, %d taken, %d returned, %d tickets"
        .formatted(number, status, deadline, purchase, captured, refunded, tickets);
  }
}
