package dev.doublebook.attacker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

/** Sends requests at the same moment and says what the answers mean for a rule. */
abstract class Scenarios {

  /** UNCLEAR: the sale left too much unanswered to say anything about the rule. */
  enum Outcome {
    HELD,
    BROKEN,
    UNCLEAR
  }

  record Result(String name, long attempts, String observed, Outcome outcome) {}

  /** The counters before a scenario, to tell what belongs to it. */
  record Start(long attempts, long failures) {}

  /** The provider's test card that simply works. */
  static final String OK = "ok";

  final Api api;

  Scenarios(Api api) {
    this.api = api;
  }

  final Start start() {
    return new Start(api.attempts(), api.failures());
  }

  /** What was answered can break a rule. A rule has held only if everything was answered. */
  final Result result(String name, String observed, boolean broken, boolean held, Start start) {
    long failures = api.failures() - start.failures();
    Outcome outcome =
        broken ? Outcome.BROKEN : held && failures == 0 ? Outcome.HELD : Outcome.UNCLEAR;
    return new Result(
        name,
        api.attempts() - start.attempts(),
        failures == 0 ? observed : observed + ", failed requests: " + failures,
        outcome);
  }

  /** The attack needs a seat to begin with and did not get one. */
  final Result noSeat(String name, Api.Reply hold, Start start) {
    return result(name, "no seat to begin with: " + hold.status(), false, false, start);
  }

  final int ticketCount(String token) {
    return api.tickets(token).count();
  }

  /** The numbers of tickets that buyers have, for a report. */
  static String each(Collection<Integer> counts) {
    return counts.stream()
        .distinct()
        .sorted()
        .map(count -> count == Api.UNKNOWN ? "unknown" : count.toString())
        .collect(Collectors.joining(", "));
  }

  final List<Api.Session> sessions(int count) throws Exception {
    return together(Collections.nCopies(count, api::session));
  }

  /** Releases every call at the same moment and returns the results in call order. */
  static <T> List<T> together(List<Callable<T>> calls) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<T> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<T>> futures = new ArrayList<>();
      for (Callable<T> call : calls) {
        futures.add(
            pool.submit(() -> {
              start.await();
              return call.call();
            }));
      }
      start.countDown();
      for (Future<T> future : futures) {
        results.add(future.get());
      }
    }
    return results;
  }

  static String holdId(Api.Reply hold) {
    return hold.body().path("holdId").asString("none");
  }

  static Map<String, Long> refusals(List<Api.Reply> replies) {
    Map<String, Long> codes = new TreeMap<>();
    for (Api.Reply reply : replies) {
      if (!reply.ok()) {
        codes.merge(reply.status() + " " + reply.code(), 1L, Long::sum);
      }
    }
    return codes;
  }

  static boolean okOrRefused(List<Api.Reply> replies) {
    return replies.stream().allMatch(r -> r.ok() || r.status() == 409);
  }
}
