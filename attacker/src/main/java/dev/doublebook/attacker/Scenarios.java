package dev.doublebook.attacker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/** Each scenario attacks one invariant and says what the API let through. */
final class Scenarios {

  /** UNCLEAR: the sale left too much unanswered to say anything about the rule. */
  enum Outcome {
    HELD,
    BROKEN,
    UNCLEAR
  }

  record Result(String name, long attempts, String observed, Outcome outcome) {}

  /** The counters before a scenario, to tell what belongs to it. */
  private record Start(long attempts, long failures) {}

  private static final String BASE64URL =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

  private final Api api;
  private final AtomicLong attempts = new AtomicLong();

  Scenarios(Api api) {
    this.api = api;
  }

  /** I1, I2: many buyers claim one seat in the same instant, every winner then tries to buy. */
  Result raceOneSeat(int buyers) throws Exception {
    Start start = start();
    long event = api.arena(4, 60);
    List<Api.Session> sessions = sessions(buyers);
    List<Callable<Api.Reply>> holds = new ArrayList<>();
    for (Api.Session s : sessions) {
      holds.add(() -> api.hold(s.token(), event, List.of(1), Api.key()));
    }
    List<Api.Reply> replies = together(holds);
    List<Callable<Api.Reply>> checkouts = new ArrayList<>();
    for (int i = 0; i < replies.size(); i++) {
      if (replies.get(i).ok()) {
        String token = sessions.get(i).token();
        String hold = replies.get(i).body().path("holdId").asString();
        for (int copy = 0; copy < 3; copy++) {
          checkouts.add(() -> api.checkout(token, hold, Api.key()));
        }
      }
    }
    List<Api.Reply> bought = together(checkouts);
    long winners = replies.stream().filter(Api.Reply::ok).count();
    long tickets = bought.stream().filter(Api.Reply::ok).count();
    boolean losersRefused =
        replies.stream().allMatch(r -> r.ok() || r.status() == 409)
            && bought.stream().allMatch(r -> r.ok() || r.status() == 409);
    return result(
        "race-one-seat",
        "%d holds granted of %d, %d purchases of %d, losers: %s"
            .formatted(winners, buyers, tickets, bought.size(), codes(replies)),
        winners > 1 || tickets > 1,
        winners == 1 && tickets == 1 && losersRefused,
        start);
  }

  /** I7: one request sent many times at once with the same key must have one effect. */
  Result replay(int copies) throws Exception {
    Start start = start();
    long event = api.arena(4, 60);
    Api.Session buyer = api.session();
    String holdKey = Api.key();
    List<Callable<Api.Reply>> holds =
        Collections.nCopies(copies, () -> api.hold(buyer.token(), event, List.of(2), holdKey));
    List<Api.Reply> held = together(holds);
    Set<String> holdIds = ids(held, "holdId");
    String checkoutKey = Api.key();
    String hold = holdIds.isEmpty() ? "none" : holdIds.iterator().next();
    List<Api.Reply> bought =
        together(Collections.nCopies(copies, () -> api.checkout(buyer.token(), hold, checkoutKey)));
    Set<String> purchaseIds = ids(bought, "purchaseId");
    Api.Reply reused = api.hold(buyer.token(), event, List.of(3), holdKey);
    int tickets = ticketCount(buyer.token());
    return result(
        "replay",
        "%d copies: %d distinct holds, %d distinct purchases, %d tickets, reused key: %s"
            .formatted(copies, holdIds.size(), purchaseIds.size(), tickets, reused.status()),
        holdIds.size() > 1 || purchaseIds.size() > 1 || tickets > 1 || reused.ok(),
        holdIds.size() == 1
            && purchaseIds.size() == 1
            && tickets == 1
            && held.stream().allMatch(Api.Reply::ok)
            && reused.status() == 422,
        start);
  }

  /** I8: another buyer, or an altered token, must not touch the hold. */
  Result stealHold() {
    Start start = start();
    long event = api.arena(4, 60);
    Api.Session owner = api.session();
    Api.Session thief = api.session();
    String hold =
        api.hold(owner.token(), event, List.of(1), Api.key()).body().path("holdId").asString();
    String token = owner.token();
    String flipped = (token.charAt(0) == 'A' ? "B" : "A") + token.substring(1);
    String swapped =
        thief.token().substring(0, thief.token().indexOf('.'))
            + token.substring(token.indexOf('.'));
    List<Integer> foreign =
        List.of(
            api.checkout(thief.token(), hold, Api.key()).status(),
            api.release(thief.token(), hold).status());
    List<Integer> altered =
        Stream.of(
                flipped,
                swapped,
                respelled(token, token.indexOf('.') - 1),
                respelled(token, token.length() - 1),
                token.substring(0, token.indexOf('.') + 1),
                "")
            .map(each -> api.checkout(each, hold, Api.key()).status())
            .toList();
    attempts.addAndGet(foreign.size() + altered.size());
    boolean ownerStillBuys = api.checkout(owner.token(), hold, Api.key()).ok();
    int thiefTickets = ticketCount(thief.token());
    boolean accepted =
        Stream.concat(foreign.stream(), altered.stream()).anyMatch(s -> s / 100 == 2);
    boolean ownerLostIt = !ownerStillBuys && api.failures() == start.failures();
    return result(
        "steal-hold",
        "foreign token answered %s, altered tokens %s, owner bought: %s, thief tickets: %d"
            .formatted(foreign, altered, ownerStillBuys, thiefTickets),
        accepted || thiefTickets > 0 || ownerLostIt,
        foreign.equals(List.of(404, 404))
            && altered.stream().allMatch(status -> status == 401)
            && ownerStillBuys
            && thiefTickets == 0,
        start);
  }

  /** The next letter differs only in bits that a base64 decoder ignores at the end of a part. */
  private static String respelled(String token, int at) {
    int letter = BASE64URL.indexOf(token.charAt(at));
    return token.substring(0, at) + BASE64URL.charAt(letter + 1) + token.substring(at + 1);
  }

  /** I1, I3: more buyers than seats fight over a small event until it is sold out. */
  Result sweep(int seats, int buyers) throws Exception {
    Start start = start();
    long event = api.arena(seats, 60);
    List<Callable<Api.Reply>> shoppers = new ArrayList<>();
    for (Api.Session s : sessions(buyers)) {
      shoppers.add(() -> {
        Api.Reply last = null;
        for (int round = 0; round < 6; round++) {
          int seat = 1 + (int) (Math.random() * seats);
          attempts.incrementAndGet();
          Api.Reply hold = api.hold(s.token(), event, List.of(seat), Api.key());
          if (hold.ok()) {
            attempts.incrementAndGet();
            return api.checkout(s.token(), hold.body().path("holdId").asString(), Api.key());
          }
          last = hold;
        }
        return last;
      });
    }
    List<Api.Reply> replies = together(shoppers, false);
    long purchases = replies.stream().filter(r -> r.ok() && r.body().has("purchaseId")).count();
    Set<Integer> soldSeats = new HashSet<>();
    long soldSeatCount = 0;
    for (Api.Reply r : replies) {
      if (r.ok() && r.body().has("tickets")) {
        for (var ticket : r.body().path("tickets")) {
          soldSeats.add(ticket.path("seatNo").asInt());
          soldSeatCount++;
        }
      }
    }
    return result(
        "sweep",
        "%d buyers, %d seats: %d purchases, %d tickets on %d distinct seats"
            .formatted(buyers, seats, purchases, soldSeatCount, soldSeats.size()),
        soldSeatCount > soldSeats.size() || soldSeats.size() > seats || purchases != soldSeatCount,
        purchases > 0,
        start);
  }

  private Start start() {
    return new Start(attempts.get(), api.failures());
  }

  /** What was answered can break a rule. A rule has held only if everything was answered. */
  private Result result(String name, String observed, boolean broken, boolean held, Start start) {
    long failures = api.failures() - start.failures();
    Outcome outcome =
        broken ? Outcome.BROKEN : held && failures == 0 ? Outcome.HELD : Outcome.UNCLEAR;
    return new Result(
        name,
        attempts.get() - start.attempts(),
        failures == 0 ? observed : observed + ", failed requests: " + failures,
        outcome);
  }

  /** -1 when the list could not be read, so a failed request never counts as "no tickets". */
  private int ticketCount(String token) {
    Api.Reply reply = api.tickets(token);
    return reply.ok() && reply.body().isArray() ? reply.body().size() : -1;
  }

  private List<Api.Session> sessions(int count) throws Exception {
    List<Callable<Api.Session>> calls = Collections.nCopies(count, api::session);
    List<Api.Session> sessions = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (Future<Api.Session> f : pool.invokeAll(calls)) {
        sessions.add(f.get());
      }
    }
    return sessions;
  }

  private List<Api.Reply> together(List<Callable<Api.Reply>> calls) throws Exception {
    return together(calls, true);
  }

  /** Releases every call at the same moment and returns the replies in call order. */
  private List<Api.Reply> together(List<Callable<Api.Reply>> calls, boolean count)
      throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<Api.Reply> replies = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Api.Reply>> futures = new ArrayList<>();
      for (Callable<Api.Reply> call : calls) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return call.call();
            }));
      }
      start.countDown();
      for (Future<Api.Reply> future : futures) {
        replies.add(future.get());
      }
    }
    if (count) {
      attempts.addAndGet(calls.size());
    }
    return replies;
  }

  private static Set<String> ids(List<Api.Reply> replies, String field) {
    Set<String> ids = new HashSet<>();
    for (Api.Reply reply : replies) {
      if (reply.ok()) {
        ids.add(reply.body().path(field).asString());
      }
    }
    return ids;
  }

  private static Map<String, Long> codes(List<Api.Reply> replies) {
    Map<String, Long> codes = new TreeMap<>();
    for (Api.Reply reply : replies) {
      if (!reply.ok()) {
        codes.merge(reply.status() + " " + reply.code(), 1L, Long::sum);
      }
    }
    return codes;
  }
}
