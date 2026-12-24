package dev.doublebook.attacker;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Attacks on who gets a seat, and for how long. */
final class SeatScenarios extends Scenarios {

  private static final String BASE64URL =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

  /** Long enough to get a request through on a busy machine. */
  private static final int SHORT_HOLD_SECONDS = 2;

  SeatScenarios(Api api) {
    super(api);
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
        String hold = holdId(replies.get(i));
        for (int copy = 0; copy < 3; copy++) {
          checkouts.add(() -> api.buy(token, hold, OK, Api.key()));
        }
      }
    }
    List<Api.Reply> bought = together(checkouts);
    long winners = replies.stream().filter(Api.Reply::ok).count();
    long purchases = bought.stream().filter(Api.Reply::ok).count();
    boolean paid = bought.stream().anyMatch(Api.Reply::isPaid);
    return result(
        "race-one-seat",
        "%d holds granted of %d, %d purchases of %d, losers: %s"
            .formatted(winners, buyers, purchases, bought.size(), refusals(replies)),
        winners > 1 || purchases > 1,
        winners == 1 && purchases == 1 && paid && okOrRefused(replies) && okOrRefused(bought),
        start);
  }

  /** I2: groups of seats that overlap, each named in another order. */
  Result overlap(int buyers) throws Exception {
    Start start = start();
    int seats = 8;
    long event = api.arena(seats, 60);
    List<Callable<Api.Reply>> holds = new ArrayList<>();
    for (Api.Session s : sessions(buyers)) {
      int first = ThreadLocalRandom.current().nextInt(seats);
      List<Integer> group =
          new ArrayList<>(IntStream.range(0, 4).mapToObj(i -> 1 + (first + i) % seats).toList());
      Collections.shuffle(group);
      holds.add(() -> api.hold(s.token(), event, group, Api.key()));
    }
    List<Api.Reply> replies = together(holds);
    List<Integer> granted = new ArrayList<>();
    for (Api.Reply reply : replies) {
      reply.body().path("seats").forEach(seat -> granted.add(seat.asInt()));
    }
    long holdsGranted = replies.stream().filter(Api.Reply::ok).count();
    return result(
        "multi-seat-overlap",
        "%d holds granted of %d, %d seats given out, %d of them different"
            .formatted(holdsGranted, buyers, granted.size(), Set.copyOf(granted).size()),
        granted.size() > Set.copyOf(granted).size(),
        holdsGranted > 0 && okOrRefused(replies),
        start);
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
          int seat = 1 + ThreadLocalRandom.current().nextInt(seats);
          Api.Reply hold = api.hold(s.token(), event, List.of(seat), Api.key());
          if (hold.ok()) {
            return api.buy(s.token(), holdId(hold), OK, Api.key());
          }
          last = hold;
        }
        return last;
      });
    }
    List<Api.Reply> replies = together(shoppers);
    long purchases = replies.stream().filter(Api.Reply::isPaid).count();
    List<Integer> sold = new ArrayList<>();
    for (Api.Reply reply : replies) {
      reply.body().path("tickets").forEach(ticket -> sold.add(ticket.path("seatNo").asInt()));
    }
    int different = Set.copyOf(sold).size();
    return result(
        "sweep",
        "%d buyers, %d seats: %d purchases, %d tickets on %d distinct seats"
            .formatted(buyers, seats, purchases, sold.size(), different),
        sold.size() > different || different > seats || purchases != sold.size(),
        purchases > 0,
        start);
  }

  /** I7: one request sent many times at once with the same key must have one effect. */
  Result replay(int copies) throws Exception {
    Start start = start();
    long event = api.arena(4, 60);
    Api.Session buyer = api.session();
    String holdKey = Api.key();
    List<Api.Reply> held =
        together(
            Collections.nCopies(copies, () -> api.hold(buyer.token(), event, List.of(2), holdKey)));
    Set<String> holdIds = ids(held, "holdId");
    String checkoutKey = Api.key();
    String hold = holdIds.isEmpty() ? "none" : holdIds.iterator().next();
    List<Api.Reply> bought =
        together(Collections.nCopies(copies, () -> api.buy(buyer.token(), hold, OK, checkoutKey)));
    Set<String> purchaseIds = ids(bought, "purchaseId");
    Api.Reply reused = api.hold(buyer.token(), event, List.of(3), holdKey);
    int tickets = ticketCount(buyer.token());
    return result(
        "replay",
        "%d copies: %d distinct holds, %d distinct purchases, tickets: %s, reused key: %s"
            .formatted(
                copies,
                holdIds.size(),
                purchaseIds.size(),
                each(List.of(tickets)),
                reused.status()),
        holdIds.size() > 1 || purchaseIds.size() > 1 || tickets > 1 || reused.ok(),
        holdIds.size() == 1
            && purchaseIds.size() == 1
            && tickets == 1
            && held.stream().allMatch(Api.Reply::ok)
            && reused.status() == 422,
        start);
  }

  /** I7: the client hangs up before the answer comes and asks again with the same key. */
  Result hangUp(int buyers) throws Exception {
    Start start = start();
    long event = api.arena(buyers, 60);
    List<Callable<Integer>> shoppers = new ArrayList<>();
    List<Api.Session> sessions = sessions(buyers);
    for (int i = 0; i < buyers; i++) {
      String token = sessions.get(i).token();
      List<Integer> seat = List.of(i + 1);
      shoppers.add(() -> {
        String holdKey = Api.key();
        api.hangUp(() -> api.hold(token, event, seat, holdKey));
        Api.Reply hold = api.hold(token, event, seat, holdKey);
        String checkoutKey = Api.key();
        api.hangUp(() -> api.checkout(token, holdId(hold), OK, checkoutKey));
        api.buy(token, holdId(hold), OK, checkoutKey);
        return ticketCount(token);
      });
    }
    List<Integer> tickets = together(shoppers);
    return result(
        "connection-abort",
        "%d buyers hung up twice and asked again, tickets each: %s"
            .formatted(buyers, each(tickets)),
        tickets.stream().anyMatch(count -> count > 1),
        tickets.stream().allMatch(count -> count == 1),
        start);
  }

  /** I8: another buyer, or an altered token, must not touch the hold. */
  Result stealHold() {
    Start start = start();
    long event = api.arena(4, 60);
    Api.Session owner = api.session();
    Api.Session thief = api.session();
    String hold = holdId(api.hold(owner.token(), event, List.of(1), Api.key()));
    String token = owner.token();
    String flipped = (token.charAt(0) == 'A' ? "B" : "A") + token.substring(1);
    String swapped =
        thief.token().substring(0, thief.token().indexOf('.'))
            + token.substring(token.indexOf('.'));
    List<Integer> foreign =
        List.of(
            api.checkout(thief.token(), hold, OK, Api.key()).status(),
            api.release(thief.token(), hold).status());
    List<Integer> altered =
        Stream.of(
                flipped,
                swapped,
                respelled(token, token.indexOf('.') - 1),
                respelled(token, token.length() - 1),
                token.substring(0, token.indexOf('.') + 1),
                "")
            .map(each -> api.checkout(each, hold, OK, Api.key()).status())
            .toList();
    Api.Reply bought = api.buy(owner.token(), hold, OK, Api.key());
    List<Integer> looks =
        Stream.of(thief.token(), flipped)
            .map(each -> api.purchase(each, bought.purchaseId()).status())
            .toList();
    int thiefTickets = ticketCount(thief.token());
    boolean accepted =
        Stream.of(foreign, altered, looks).flatMap(List::stream).anyMatch(s -> s / 100 == 2);
    boolean ownerLostIt = !bought.ok() && api.failures() == start.failures();
    return result(
        "steal-hold",
        "foreign token answered %s, altered tokens %s, owner bought: %s, thief tickets: %s"
            .formatted(foreign, altered, bought.ok(), each(List.of(thiefTickets))),
        accepted || thiefTickets > 0 || ownerLostIt,
        foreign.equals(List.of(404, 404))
            && altered.stream().allMatch(status -> status == 401)
            && looks.equals(List.of(404, 401))
            && bought.isPaid()
            && thiefTickets == 0,
        start);
  }

  /** The next letter differs only in bits that a base64 decoder ignores at the end of a part. */
  private static String respelled(String token, int at) {
    int letter = BASE64URL.indexOf(token.charAt(at));
    return token.substring(0, at) + BASE64URL.charAt(letter + 1) + token.substring(at + 1);
  }

  /** I2, I6: at the very end of a hold its owner pays while others want the seat. */
  Result expiredHold(int rivals) throws Exception {
    String name = "expired-hold-race";
    Start start = start();
    long event = api.arena(1, SHORT_HOLD_SECONDS);
    Api.Session owner = api.session();
    List<Api.Session> others = sessions(rivals);
    Api.Reply hold = api.hold(owner.token(), event, List.of(1), Api.key());
    long end = System.nanoTime() + Duration.ofSeconds(SHORT_HOLD_SECONDS).toNanos();
    if (!hold.ok()) {
      return noSeat(name, hold, start);
    }
    List<Callable<Api.Reply>> calls = new ArrayList<>();
    calls.add(() -> {
      sleepUntil(end, ThreadLocalRandom.current().nextInt(-20, 20));
      return api.buy(owner.token(), holdId(hold), OK, Api.key());
    });
    for (Api.Session other : others) {
      calls.add(() -> {
        Api.Reply claim = null;
        for (int millis : new int[] {-30, 0, 30, 200}) {
          sleepUntil(end, millis + ThreadLocalRandom.current().nextInt(20));
          claim = api.hold(other.token(), event, List.of(1), Api.key());
          if (claim.ok()) {
            return api.buy(other.token(), holdId(claim), OK, Api.key());
          }
        }
        return claim;
      });
    }
    List<Api.Reply> replies = together(calls);
    long buyers = replies.stream().filter(Api.Reply::isPaid).count();
    return result(
        name,
        "%d buyers got the seat, the first owner among them: %s, the others: %s"
            .formatted(buyers, replies.getFirst().isPaid(), refusals(replies)),
        buyers > 1,
        buyers == 1 && okOrRefused(replies),
        start);
  }

  /** I6: whoever let a hold expire cannot keep the seat by asking for it again and again. */
  Result reholdLoop() throws Exception {
    String name = "rehold-loop";
    Start start = start();
    long event = api.arena(2, SHORT_HOLD_SECONDS);
    Api.Session greedy = api.session();
    Api.Session other = api.session();
    Api.Reply first = api.hold(greedy.token(), event, List.of(1, 2), Api.key());
    if (!first.ok()) {
      return noSeat(name, first, start);
    }
    OffsetDateTime deadline = OffsetDateTime.parse(first.body().path("expiresAt").asString());
    Thread.sleep(SHORT_HOLD_SECONDS * 1000 - 200);
    boolean otherGotIn = false;
    Api.Reply again = null;
    long giveUp = System.nanoTime() + Duration.ofSeconds(10).toNanos();
    while ((again == null || again.status() == 409) && System.nanoTime() < giveUp) {
      Thread.sleep(50);
      again = api.hold(greedy.token(), event, List.of(1), Api.key());
      otherGotIn |= !otherGotIn && api.hold(other.token(), event, List.of(2), Api.key()).ok();
    }
    if (!again.ok()) {
      return result(name, "never got it again: " + again.status(), false, false, start);
    }
    OffsetDateTime back = OffsetDateTime.parse(again.body().path("serverTime").asString());
    double pause = Duration.between(deadline, back).toMillis() / 1000.0;
    return result(
        name,
        "the same buyer had to wait for %.2f s, another one got in before: %s"
            .formatted(pause, otherGotIn),
        pause < SHORT_HOLD_SECONDS / 2.0,
        otherGotIn,
        start);
  }

  /** I1, I2, I6: buyers act at random, and all that they are told has to make sense together. */
  Result randomCrowd(int buyers) throws Exception {
    Start start = start();
    RandomBuyers.Rules rules =
        new RandomBuyers.Rules(
            8,
            Duration.ofSeconds(SHORT_HOLD_SECONDS),
            Duration.ofSeconds(SHORT_HOLD_SECONDS * 3 / 2),
            Duration.ofSeconds(30),
            Duration.ZERO);
    long event = api.arena(rules.seats(), SHORT_HOLD_SECONDS);
    if (api.failures() > start.failures()) {
      return result("random-crowd", "there was no event to attack", false, false, start);
    }
    Instant end = Instant.now().plusSeconds(5);
    RandomBuyers.Outcome told =
        new RandomBuyers(api, event, rules)
            .run(buyers, () -> Instant.now().isBefore(end), ThreadLocalRandom.current().nextLong());
    boolean broken = !told.contradictions().isEmpty();
    String fits = broken ? "do not fit together" : "fit together";
    return result(
        "random-crowd",
        "%d holds and %d paid purchases, %d answers about %d seats %s%s"
            .formatted(
                told.holds(),
                told.paid(),
                told.answers(),
                rules.seats(),
                fits,
                Stream.concat(told.contradictions().stream(), told.surprises().stream())
                    .findFirst()
                    .map(first -> ". " + first)
                    .orElse("")),
        broken,
        told.holds() > 0 && told.surprises().isEmpty(),
        start);
  }

  private static void sleepUntil(long nanoTime, int plusMillis) throws InterruptedException {
    Thread.sleep(
        Duration.ofNanos(Math.max(0, nanoTime + plusMillis * 1_000_000L - System.nanoTime())));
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
}
