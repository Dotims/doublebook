package dev.doublebook.attacker;

import dev.doublebook.attacker.SeatHistory.Answer;
import dev.doublebook.attacker.SeatHistory.Ended;
import dev.doublebook.attacker.SeatHistory.Extended;
import dev.doublebook.attacker.SeatHistory.Fact;
import dev.doublebook.attacker.SeatHistory.Held;
import dev.doublebook.attacker.SeatHistory.Lost;
import dev.doublebook.attacker.SeatHistory.Refused;
import dev.doublebook.attacker.SeatHistory.Seen;
import dev.doublebook.attacker.SeatHistory.Sold;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;

/**
 * Buyers who hold, release, buy and look at random, and write down what they were told. A request
 * without an answer is repeated with the same key until there is one, so nobody is left who does
 * not know what became of it. In the end the answers about every seat have to make sense together.
 */
final class RandomBuyers {

  /**
   * @param hold how long a hold lasts
   * @param payment how much longer it lasts after the checkout
   * @param patience how long a buyer waits for the sale to answer or a purchase to end
   * @param clockMoves how far somebody moves the clock of the sale in the meantime
   */
  record Rules(
      int seats, Duration hold, Duration payment, Duration patience, Duration clockMoves) {}

  /**
   * @param answers what buyers were told about seats
   * @param undecided what a request was told that had to be repeated, for example "0 IO_ERROR"
   * @param longestWait how long it took at most until a request had its answer, all tries together
   * @param contradictions answers that cannot all be true
   * @param surprises what else went wrong. It does not prove that the sale is broken
   */
  record Outcome(
      int answers,
      int holds,
      int paid,
      Set<String> undecided,
      Duration longestWait,
      List<String> contradictions,
      List<String> surprises) {}

  private record Told(Instant first, Instant until, int tries, Api.Reply reply) {}

  /** The sale was silent for longer than the patience of a buyer. */
  private static final class Unanswered extends RuntimeException {}

  private static final List<String> TAKES_MONEY =
      List.of("ok", "slow", "hangs", "errors", "silent", "repeats", "reorders");
  private static final List<String> GIVES_NO_TICKETS = List.of("declined", "underpays");

  private final Api api;
  private final long event;
  private final Rules rules;
  private final Map<Integer, ConcurrentLinkedQueue<Answer>> answers = new ConcurrentHashMap<>();
  private final Set<String> undecided = ConcurrentHashMap.newKeySet();
  private final Set<String> contradictions = ConcurrentHashMap.newKeySet();
  private final Set<String> surprises = ConcurrentHashMap.newKeySet();
  private final AtomicInteger holds = new AtomicInteger();
  private final AtomicInteger paid = new AtomicInteger();
  private final AtomicLong longestWaitMs = new AtomicLong();
  private Duration aheadAtLeast = Duration.ofDays(-1);
  private Duration aheadAtMost = Duration.ofDays(1);

  RandomBuyers(Api api, long event, Rules rules) {
    this.api = api;
    this.event = event;
    this.rules = rules;
  }

  /** How many holds the buyers have been given so far. */
  int holds() {
    return holds.get();
  }

  /** Everybody goes on until the sale closes and then brings to an end what is still open. */
  Outcome run(int buyers, BooleanSupplier saleIsOpen, long seed) throws Exception {
    List<Callable<Void>> all = new ArrayList<>();
    for (int i = 0; i < buyers; i++) {
      Random random = new Random(seed + i);
      all.add(() -> {
        while (saleIsOpen.getAsBoolean()) {
          try {
            visit(random);
          } catch (Unanswered e) {
            surprises.add("a buyer never got an answer");
          }
        }
        return null;
      });
    }
    Scenarios.together(all);
    judge();
    return new Outcome(
        answers.values().stream().mapToInt(ConcurrentLinkedQueue::size).sum(),
        holds.get(),
        paid.get(),
        Set.copyOf(undecided),
        Duration.ofMillis(longestWaitMs.get()),
        List.copyOf(contradictions),
        List.copyOf(surprises));
  }

  private void visit(Random random) throws InterruptedException {
    String token = untilAnswered(api::newSession).reply().body().path("token").asString();
    Set<String> tickets = new TreeSet<>();
    boolean stays = true;
    for (int i = 0; stays && i < 5; i++) {
      Thread.sleep(random.nextInt(50));
      if (random.nextInt(4) == 0) {
        look();
      }
      stays = shop(random, token, tickets);
    }
    checkTickets(token, tickets);
  }

  /**
   * @return false if the buyer leaves, because a hold of theirs has to end by itself
   */
  private boolean shop(Random random, String token, Set<String> tickets)
      throws InterruptedException {
    List<Integer> seats = popularSeats(random);
    String key = Api.key();
    Told told = untilAnswered(() -> api.hold(token, event, seats, key));
    JsonNode body = told.reply().body();
    if (!told.reply().ok()) {
      switch (told.reply().code()) {
        case "SEATS_TAKEN" ->
            body.path("taken").forEach(seat -> note(List.of(seat.asInt()), told, new Refused()));
        case "COOLDOWN" -> {}
        default -> unexpected("a hold", told);
      }
      return true;
    }
    holds.incrementAndGet();
    compareClocks(told, time(body, "serverTime"));
    String hold = body.path("holdId").asString();
    Instant deadline = time(body, "expiresAt");
    note(seats, told, new Held(hold, deadline));

    int choice = random.nextInt(100);
    if (choice < 30) {
      return release(token, hold, seats);
    }
    if (choice < 45) {
      return false;
    }
    if (choice < 60) {
      Thread.sleep(rules.hold().plusMillis(random.nextInt(-60, 40)));
    }
    return pay(random, token, new Held(hold, deadline), seats, tickets);
  }

  private boolean release(String token, String hold, List<Integer> seats)
      throws InterruptedException {
    Told told = untilAnswered(() -> api.release(token, hold));
    if (told.reply().ok()) {
      note(seats, told, new Ended(hold));
      return true;
    }
    if (!told.reply().code().equals("HOLD_NOT_FOUND")) {
      unexpected("a release", told);
    }
    // An earlier try may have ended the hold, and only its answer was lost.
    note(seats, told, told.tries() > 1 ? new Ended(hold) : new Lost(hold));
    return false;
  }

  private boolean pay(
      Random random, String token, Held held, List<Integer> seats, Set<String> tickets)
      throws InterruptedException {
    // If many seats were sold, there would soon be nothing left to fight over.
    List<String> cards = random.nextInt(12) == 0 ? TAKES_MONEY : GIVES_NO_TICKETS;
    String card = cards.get(random.nextInt(cards.size()));
    String key = Api.key();
    Told told = untilAnswered(() -> api.checkout(token, held.hold(), card, key));
    if (!told.reply().ok()) {
      if (!told.reply().code().equals("HOLD_LOST")) {
        unexpected("a checkout", told);
      }
      note(seats, told, new Lost(held.hold()));
      return false;
    }
    note(seats, told, new Extended(held.hold(), held.deadline().plus(rules.payment())));
    Api.Reply purchase = told.reply();
    Instant giveUp = Instant.now().plus(rules.patience());
    while (purchase.isOpen()) {
      if (Instant.now().isAfter(giveUp)) {
        surprises.add("a purchase is still " + purchase.purchaseStatus());
        return false;
      }
      Thread.sleep(50);
      Told answer = untilAnswered(() -> api.purchase(token, told.reply().purchaseId()));
      if (!answer.reply().ok()) {
        unexpected("a question about a purchase", answer);
        return false;
      }
      purchase = answer.reply();
    }
    Fact end = purchase.isPaid() ? new Sold(held.hold()) : new Ended(held.hold());
    note(seats, new Told(told.first(), Instant.now(), told.tries(), purchase), end);

    Set<String> bought = ticketIds(purchase.body().path("tickets"));
    if (bought.size() != (purchase.isPaid() ? seats.size() : 0)) {
      contradictions.add(
          "purchase %s is %s with %d tickets for %d seats"
              .formatted(
                  purchase.purchaseId(), purchase.purchaseStatus(), bought.size(), seats.size()));
    }
    paid.addAndGet(purchase.isPaid() ? 1 : 0);
    tickets.addAll(bought);
    return true;
  }

  private void look() throws InterruptedException {
    Told told = untilAnswered(() -> api.seats(event));
    if (!told.reply().ok()) {
      unexpected("a look at the map", told);
      return;
    }
    for (JsonNode seat : told.reply().body()) {
      note(List.of(seat.path("no").asInt()), told, new Seen(seat.path("status").asString()));
    }
  }

  private void checkTickets(String token, Set<String> bought) throws InterruptedException {
    Told told = untilAnswered(() -> api.tickets(token));
    if (!told.reply().ok()) {
      unexpected("a question about tickets", told);
      return;
    }
    Set<String> shown = ticketIds(told.reply().body());
    if (!shown.equals(bought)) {
      contradictions.add("a buyer bought the tickets " + bought + " and is shown " + shown);
    }
  }

  /** The same request with the same key until the sale says something about it. */
  private Told untilAnswered(Supplier<Api.Reply> request) throws InterruptedException {
    Instant first = Instant.now();
    for (int tries = 1; ; tries++) {
      Api.Reply reply = request.get();
      Instant now = Instant.now();
      if (reply.status() > 0 && reply.status() < 500) {
        longestWaitMs.accumulateAndGet(Duration.between(first, now).toMillis(), Math::max);
        return new Told(first, now, tries, reply);
      }
      undecided.add(reply.status() + " " + reply.code());
      if (now.isAfter(first.plus(rules.patience()))) {
        throw new Unanswered();
      }
      Thread.sleep(100);
    }
  }

  private void note(List<Integer> seats, Told told, Fact fact) {
    Answer answer = new Answer(told.first(), told.until(), fact);
    seats.forEach(
        seat -> answers.computeIfAbsent(seat, any -> new ConcurrentLinkedQueue<>()).add(answer));
  }

  private void unexpected(String request, Told told) {
    surprises.add(
        "%s was answered %d %s".formatted(request, told.reply().status(), told.reply().code()));
  }

  /** The sale read its clock at some moment between the request and the answer. */
  private synchronized void compareClocks(Told told, Instant saleTime) {
    Duration least = Duration.between(told.until(), saleTime);
    Duration most = Duration.between(told.first(), saleTime);
    aheadAtLeast = least.compareTo(aheadAtLeast) > 0 ? least : aheadAtLeast;
    aheadAtMost = most.compareTo(aheadAtMost) < 0 ? most : aheadAtMost;
  }

  private void judge() {
    Duration ahead = aheadAtLeast.plus(aheadAtMost).dividedBy(2);
    Duration error = aheadAtMost.minus(aheadAtLeast).dividedBy(2);
    if (!rules.clockMoves().isZero()) {
      ahead = Duration.ZERO;
      error = rules.clockMoves();
    } else if (error.isNegative()) {
      surprises.add("the clock of the sale has moved by " + error.multipliedBy(-2));
      return;
    }
    for (Map.Entry<Integer, ConcurrentLinkedQueue<Answer>> seat : answers.entrySet()) {
      List<Answer> bySaleTime = new ArrayList<>();
      for (Answer answer : seat.getValue()) {
        bySaleTime.add(
            new Answer(answer.from().plus(ahead), answer.until().plus(ahead), answer.fact()));
      }
      SeatHistory.problem(bySaleTime, error)
          .ifPresent(problem -> contradictions.add("seat " + seat.getKey() + ": " + problem));
    }
  }

  /** Most buyers want the same few seats. */
  private List<Integer> popularSeats(Random random) {
    Set<Integer> seats = new TreeSet<>();
    int count = 1 + random.nextInt(3);
    while (seats.size() < count) {
      double r = random.nextDouble();
      seats.add(1 + (int) (rules.seats() * r * r));
    }
    return List.copyOf(seats);
  }

  private static Set<String> ticketIds(JsonNode tickets) {
    Set<String> ids = new TreeSet<>();
    tickets.forEach(ticket -> ids.add(ticket.path("ticketId").asString()));
    return ids;
  }

  private static Instant time(JsonNode body, String field) {
    return OffsetDateTime.parse(body.path(field).asString()).toInstant();
  }
}
