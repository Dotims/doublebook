package dev.doublebook.attacker;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import tools.jackson.databind.JsonNode;

/** Many buyers, one seat, told request by request. This is what the attack console shows. */
final class Race {

  /** Receives each step as soon as it has happened. */
  interface Listener {
    void step(String type, Object data);
  }

  record Start(long event, int buyers) {}

  /**
   * @param coreMs when the core picked the request up, by the core's clock. Null if it did not say
   * @param refusedBy "look" if the seat was already gone when the request came in, "guard" if the
   *     buyer waited for the seat and lost
   * @param phases where the core spent the time, in milliseconds
   */
  record Shot(
      int buyer,
      double startMs,
      Double coreMs,
      double endMs,
      int status,
      String code,
      String refusedBy,
      Map<String, Double> phases) {}

  record Checkout(int copy, double startMs, double endMs, int status, String code) {}

  /**
   * @param tickets how many valid tickets for the seat its buyers have, or null if the sale did not
   *     say
   */
  record Seat(String status, long version, Integer tickets) {}

  record Ruling(
      String obstacle,
      int newViolations,
      long eventsChecked,
      long requestsRead,
      double secondsAfterTheRace) {}

  private static final Duration VERDICT_WAIT = Duration.ofSeconds(20);

  private final Api api;

  Race(Api api) {
    this.api = api;
  }

  void run(int buyers, Listener listener) throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    long event = api.arena(1, 60);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Callable<Api.Session>> arrivals = Collections.nCopies(buyers, api::session);
      List<Api.Session> sessions = new ArrayList<>();
      for (Future<Api.Session> session : pool.invokeAll(arrivals)) {
        sessions.add(session.get());
      }
      listener.step("start", new Start(event, buyers));

      CountDownLatch gate = new CountDownLatch(1);
      long[] zero = new long[1];
      Instant[] zeroAt = new Instant[1];
      List<Future<Api.Reply>> holds = new ArrayList<>();
      for (int i = 0; i < buyers; i++) {
        int buyer = i;
        holds.add(
            pool.submit(() -> {
              gate.await();
              double start = since(zero[0]);
              Api.Reply reply = api.hold(sessions.get(buyer).token(), event, List.of(1), Api.key());
              double end = since(zero[0]);
              listener.step("shot", shot(buyer, start, end, reply, zeroAt[0]));
              return reply;
            }));
      }
      zeroAt[0] = Instant.now();
      zero[0] = System.nanoTime();
      gate.countDown();

      List<String> holders = new ArrayList<>();
      List<Future<?>> checkouts = new ArrayList<>();
      for (int i = 0; i < buyers; i++) {
        Api.Reply reply = holds.get(i).get();
        if (reply.ok()) {
          String token = sessions.get(i).token();
          holders.add(token);
          String hold = reply.body().path("holdId").asString();
          for (int c = 1; c <= 3; c++) {
            int copy = c;
            checkouts.add(
                pool.submit(() -> {
                  double start = since(zero[0]);
                  Api.Reply bought = api.checkout(token, hold, Scenarios.OK, Api.key());
                  listener.step(
                      "checkout",
                      new Checkout(copy, start, since(zero[0]), bought.status(), bought.code()));
                  api.await(token, bought);
                }));
          }
        }
      }
      for (Future<?> checkout : checkouts) {
        checkout.get();
      }
      long end = System.nanoTime();

      JsonNode seat = api.seats(event).body().path(0);
      listener.step(
          "seat",
          new Seat(
              seat.path("status").asString(), seat.path("version").asLong(), tickets(holders)));

      Verdict verdict = Verdict.await(api, before, VERDICT_WAIT);
      listener.step(
          "verdict",
          new Ruling(
              verdict.obstacle(),
              verdict.newViolations(),
              verdict.eventsChecked(),
              verdict.requestsRead(),
              (System.nanoTime() - end) / 1e9));
    }
  }

  private Integer tickets(List<String> holders) {
    int tickets = 0;
    for (String token : holders) {
      int own = api.tickets(token).count();
      if (own == Api.UNKNOWN) {
        return null;
      }
      tickets += own;
    }
    return tickets;
  }

  private static Shot shot(int buyer, double start, double end, Api.Reply reply, Instant zeroAt) {
    Instant core = reply.timing().start();
    return new Shot(
        buyer,
        start,
        core == null ? null : Duration.between(zeroAt, core).toNanos() / 1e6,
        end,
        reply.status(),
        reply.code(),
        reply.body().path("refusedBy").asString(""),
        reply.timing().phases());
  }

  private static double since(long zero) {
    return (System.nanoTime() - zero) / 1e6;
  }
}
