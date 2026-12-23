package dev.doublebook.attacker;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Attacks on the way of the money. A test card tells the payment provider how to misbehave. */
final class PaymentScenarios extends Scenarios {

  private static final Duration PATIENCE = Duration.ofSeconds(10);
  private static final int SHORT_HOLD_SECONDS = 2;

  /** How a purchase ended, and how many tickets its buyer has. */
  private record End(Api.Reply purchase, int tickets) {}

  PaymentScenarios(Api api) {
    super(api);
  }

  /** I2, I5: the buyer pays for the seats and gives them back in the same instant. */
  Result releaseWhilePaying(int buyers) throws Exception {
    Start start = start();
    long event = api.arena(buyers, 60);
    List<Api.Session> sessions = sessions(buyers);
    List<Callable<Api.Reply>> calls = new ArrayList<>();
    for (int i = 0; i < buyers; i++) {
      String token = sessions.get(i).token();
      String hold = holdId(api.hold(token, event, List.of(i + 1), Api.key()));
      calls.add(() -> api.buy(token, hold, OK, Api.key()));
      calls.add(() -> api.release(token, hold));
    }
    List<Api.Reply> replies = together(calls);
    int paid = 0;
    int released = 0;
    int both = 0;
    for (int i = 0; i < replies.size(); i += 2) {
      boolean givenBack = replies.get(i + 1).ok();
      paid += replies.get(i).isPaid() ? 1 : 0;
      released += givenBack ? 1 : 0;
      both += replies.get(i).ok() && givenBack ? 1 : 0;
    }
    return result(
        "release-while-paying",
        "%d buyers: %d paid, %d gave the seat back, %d did both"
            .formatted(buyers, paid, released, both),
        both > 0,
        paid + released == buyers,
        start);
  }

  /** I4, I9: only the provider can say that a purchase is paid for. */
  Result forgedWebhook(int copies) throws Exception {
    String name = "forged-webhook";
    Start start = start();
    long event = api.arena(2, 60);
    Api.Session refused = api.session();
    Api.Session waiting = api.session();
    Api.Reply first = api.hold(refused.token(), event, List.of(1), Api.key());
    Api.Reply second = api.hold(waiting.token(), event, List.of(2), Api.key());
    if (!first.ok() || !second.ok()) {
      return noSeat(name, first.ok() ? second : first, start);
    }
    Api.Reply declined = api.buy(refused.token(), holdId(first), "declined", Api.key());
    // This provider takes the money only after the hold has ended, so nothing is paid yet.
    Api.Reply pending = api.checkout(waiting.token(), holdId(second), "late", Api.key());

    List<Callable<Api.Reply>> notices = new ArrayList<>();
    for (int i = 0; i < copies; i++) {
      for (Api.Reply purchase : List.of(declined, pending)) {
        String body = captured(purchase);
        long now = Instant.now().getEpochSecond();
        Stream.of(
                null,
                "",
                "t=" + now + ",v1=" + "0".repeat(64),
                "t=" + now + ",v1=" + sign("secret", now, body),
                "t=" + now + ",v0=" + sign("secret", now, body))
            .forEach(signature -> notices.add(() -> api.notice(signature, body)));
      }
    }
    List<Api.Reply> answers = together(notices);
    long accepted = answers.stream().filter(Api.Reply::ok).count();
    String afterDecline = api.purchase(refused.token(), declined.purchaseId()).purchaseStatus();
    String afterPending = api.purchase(waiting.token(), pending.purchaseId()).purchaseStatus();
    List<Integer> tickets = List.of(ticketCount(refused.token()), ticketCount(waiting.token()));
    return result(
        name,
        "%d of %d notices accepted, the declined purchase is %s, the open one is %s, tickets: %s"
            .formatted(accepted, answers.size(), afterDecline, afterPending, each(tickets)),
        accepted > 0 || tickets.stream().anyMatch(count -> count > 0),
        answers.stream().allMatch(r -> r.status() / 100 == 4)
            && afterDecline.equals("FAILED")
            && afterPending.equals("PENDING")
            && tickets.stream().allMatch(count -> count == 0),
        start);
  }

  /** What the provider would send. The visitor knows everything in it. */
  private static String captured(Api.Reply purchase) {
    int cents = purchase.body().path("amountCents").asInt();
    return """
    {"id": "evt_%s", "type": "payment.captured", "createdAt": "%s", "payment": {"id": "pay_1",
     "reference": "%s", "status": "captured", "amountCents": %d, "capturedCents": %d,
     "refundedCents": 0, "currency": "EUR"}}
    """
        .formatted(
            UUID.randomUUID().toString().replace("-", ""),
            Instant.now(),
            purchase.purchaseId(),
            cents,
            cents);
  }

  private static String sign(String guess, long seconds, String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(guess.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of()
          .formatHex(mac.doFinal((seconds + "." + body).getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** I9: the provider sends every notice 5 times at once. */
  Result duplicateWebhook(int buyers) throws Exception {
    return pay("duplicate-webhook", buyers, "PAID", 5, "repeats");
  }

  /** I9: the last notice that arrives says that the payment has failed. */
  Result outOfOrderWebhooks(int buyers) throws Exception {
    return pay("out-of-order-webhooks", buyers, "PAID", 3, "reorders");
  }

  /** I4: the provider took only half of the price. */
  Result underpay(int buyers) throws Exception {
    return pay("underpay", buyers, "REFUNDED", 0, "underpays");
  }

  /** I5: the money is taken, and the answer or the notice about it never comes. */
  Result providerTimeout(int buyers) throws Exception {
    return pay("provider-timeout", buyers, "PAID", 0, "hangs", "errors", "silent");
  }

  /**
   * Every buyer pays for a seat of their own, all at once.
   *
   * @param notices how many have to arrive before the end counts
   */
  private Result pay(String name, int buyers, String expected, int notices, String... cards)
      throws Exception {
    Start start = start();
    long event = api.arena(buyers * cards.length, 60);
    List<Callable<End>> shoppers = new ArrayList<>();
    int seat = 0;
    for (String card : cards) {
      for (Api.Session buyer : sessions(buyers)) {
        int own = ++seat;
        shoppers.add(() -> {
          Api.Reply hold = api.hold(buyer.token(), event, List.of(own), Api.key());
          Api.Reply end = api.buy(buyer.token(), holdId(hold), card, Api.key());
          return new End(afterNotices(notices, buyer.token(), end), ticketCount(buyer.token()));
        });
      }
    }
    List<End> ends = together(shoppers);
    int each = expected.equals("PAID") ? 1 : 0;
    Map<String, Integer> statuses = new TreeMap<>();
    ends.forEach(end -> statuses.merge(end.purchase().purchaseStatus(), 1, Integer::sum));
    List<Integer> tickets = ends.stream().map(End::tickets).toList();
    return result(
        name,
        "%d purchases with the card \"%s\": %s, tickets each: %s"
            .formatted(ends.size(), String.join("\", \"", cards), statuses, each(tickets)),
        ends.stream().anyMatch(end -> end.tickets() > each || isWrong(end, expected)),
        ends.stream()
            .allMatch(
                end -> end.tickets() == each && end.purchase().purchaseStatus().equals(expected)),
        start);
  }

  /** All of these cards take money. To give it back is always right, to keep it is not. */
  private static boolean isWrong(End end, String expected) {
    String status = end.purchase().purchaseStatus();
    return !status.equals(expected) && (status.equals("PAID") || status.equals("FAILED"));
  }

  private Api.Reply afterNotices(int wanted, String token, Api.Reply purchase)
      throws InterruptedException {
    Api.Reply last = purchase;
    long giveUp = System.nanoTime() + PATIENCE.toNanos();
    while (last.ok() && last.notices() < wanted && System.nanoTime() < giveUp) {
      Thread.sleep(100);
      last = api.purchase(token, purchase.purchaseId());
    }
    return last;
  }

  /** I5: the money comes when the hold has ended and the seat belongs to somebody else. */
  Result lateWebhook() throws Exception {
    String name = "late-webhook";
    Start start = start();
    long event = api.arena(1, SHORT_HOLD_SECONDS);
    Api.Session late = api.session();
    Api.Session next = api.session();
    Api.Reply hold = api.hold(late.token(), event, List.of(1), Api.key());
    if (!hold.ok()) {
      return noSeat(name, hold, start);
    }
    Api.Reply pending = api.checkout(late.token(), holdId(hold), "late", Api.key());
    Api.Reply takeover;
    long giveUp = System.nanoTime() + PATIENCE.toNanos();
    do {
      Thread.sleep(100);
      takeover = api.hold(next.token(), event, List.of(1), Api.key());
    } while (takeover.status() == 409 && System.nanoTime() < giveUp);
    Api.Reply second = api.buy(next.token(), holdId(takeover), OK, Api.key());
    Api.Reply first = api.await(late.token(), pending);
    int lateTickets = ticketCount(late.token());
    int nextTickets = ticketCount(next.token());
    return result(
        name,
        "the seat went to the next buyer (%s, tickets: %s), the late payment is %s, tickets: %s"
            .formatted(
                second.purchaseStatus(),
                each(List.of(nextTickets)),
                first.purchaseStatus(),
                each(List.of(lateTickets))),
        lateTickets + nextTickets > 1 || first.purchaseStatus().equals("FAILED"),
        second.isPaid()
            && first.purchaseStatus().equals("REFUNDED")
            && nextTickets == 1
            && lateTickets == 0,
        start);
  }
}
