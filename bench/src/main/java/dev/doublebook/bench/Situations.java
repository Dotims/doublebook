package dev.doublebook.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/** The moments of a sale in which strategies behave differently. Times are what buyers see. */
final class Situations {

  record Result(
      int clients,
      double seconds,
      long[] held,
      long[] refused,
      int doubleClaims,
      int conflicts,
      int deadlocks,
      long roundTrips,
      long walBytes,
      double storeCpuMicros,
      double othersPercent) {}

  static final List<String> NAMES =
      List.of("no-contention", "one-seat", "sale-start", "taken-seat");

  private static final int RACERS = 100;
  private static final int SALE_SEATS = 1000;
  private static final int SALE_CLIENTS = 200;
  private static final int BEST_SEATS = 100;
  private static final int BYSTANDERS = 8;

  private interface Script {
    void play(Client client, int index) throws Exception;
  }

  private final Rig rig;
  private final double seconds;

  Situations(Rig rig, double seconds) {
    this.rig = rig;
    this.seconds = seconds;
  }

  Result play(String situation, Strategy strategy) throws Exception {
    return switch (situation) {
      case "no-contention" -> noContention(strategy);
      case "one-seat" -> oneSeat(strategy);
      case "sale-start" -> saleStart(strategy);
      case "taken-seat" -> takenSeat(strategy);
      default -> throw new IllegalArgumentException("Unknown situation: " + situation);
    };
  }

  /** As many clients as database connections, each buying seats nobody else wants. */
  private Result noContention(Strategy strategy) throws Exception {
    int each = (int) (seconds * 400);
    return run(
        strategy,
        Rig.POOL * each,
        Rig.POOL * each,
        Rig.POOL,
        0,
        (client, index) -> {
          long end = System.nanoTime() + (long) (seconds * 1e9);
          for (int i = 1; i <= each && System.nanoTime() < end; i++) {
            client.hold(List.of(index * each + i));
          }
        });
  }

  /** Everyone wants the same free seat at the same moment, over and over with a new seat. */
  private Result oneSeat(Strategy strategy) throws Exception {
    int rounds = (int) Math.ceil(seconds * 20);
    CyclicBarrier together = new CyclicBarrier(RACERS);
    return run(
        strategy,
        rounds,
        rounds,
        RACERS,
        0,
        (client, index) -> {
          for (int seat = 1; seat <= rounds; seat++) {
            together.await();
            client.hold(List.of(seat));
          }
        });
  }

  /** Buyers with a live map take 2 adjacent seats among the best free ones until none are left. */
  private Result saleStart(Strategy strategy) throws Exception {
    AtomicIntegerArray gone = new AtomicIntegerArray(SALE_SEATS + 2);
    gone.set(SALE_SEATS + 1, 1);
    AtomicInteger front = new AtomicInteger(1);
    return run(
        strategy,
        SALE_SEATS,
        SALE_SEATS,
        SALE_CLIENTS,
        0,
        (client, index) -> {
          for (int seat = pick(gone, front); seat > 0; seat = pick(gone, front)) {
            List<Integer> pair = List.of(seat, seat + 1);
            Strategy.Answer answer = client.hold(pair);
            (answer.held() ? pair : answer.taken()).forEach(taken -> gone.set(taken, 1));
          }
        });
  }

  private static int pick(AtomicIntegerArray gone, AtomicInteger front) {
    int first = front.get();
    while (first <= SALE_SEATS && gone.get(first) == 1) {
      first++;
    }
    front.accumulateAndGet(first, Math::max);
    int[] free = new int[BEST_SEATS];
    int found = 0;
    for (int seat = first; seat < SALE_SEATS && found < BEST_SEATS; seat++) {
      if (gone.get(seat) == 0 && gone.get(seat + 1) == 0) {
        free[found++] = seat;
      }
    }
    return found == 0 ? 0 : free[ThreadLocalRandom.current().nextInt(found)];
  }

  /** A crowd keeps asking for a seat that is already held while a few others buy free seats. */
  private Result takenSeat(Strategy strategy) throws Exception {
    int each = (int) (seconds * 200);
    return run(
        strategy,
        1 + BYSTANDERS * each,
        1 + BYSTANDERS * each,
        RACERS + BYSTANDERS,
        1,
        (client, index) -> {
          long end = System.nanoTime() + (long) (seconds * 1e9);
          if (index >= BYSTANDERS) {
            while (System.nanoTime() < end) {
              client.hold(List.of(1));
            }
            return;
          }
          for (int i = 1; i <= each && System.nanoTime() < end; i++) {
            client.hold(List.of(1 + index * each + i));
            Thread.sleep(5);
          }
        });
  }

  /** Seats 1 to alreadyHeld are taken before the clock starts. */
  private Result run(
      Strategy strategy, int seats, int spareBuyers, int clients, int alreadyHeld, Script script)
      throws Exception {
    rig.reset();
    strategy.activate();
    long event = rig.event(seats);
    Queue<UUID> buyers = new ConcurrentLinkedQueue<>(rig.buyers(clients + spareBuyers + 1));
    AtomicIntegerArray grants = new AtomicIntegerArray(seats + 1);
    for (int seat = 1; seat <= alreadyHeld; seat++) {
      new Client(rig, strategy, event, buyers, grants).hold(List.of(seat));
    }

    List<Client> crew = new ArrayList<>();
    CountDownLatch start = new CountDownLatch(1);
    long tripsBefore = rig.roundTrips();
    long walBefore = rig.walBytes();
    double cpuBefore = rig.storeCpuMicros();
    Machine.Meter others = new Machine.Meter(cpuBefore);
    double took;
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      CompletionService<Void> finished = new ExecutorCompletionService<>(pool);
      for (int i = 0; i < clients; i++) {
        int index = i;
        Client client = new Client(rig, strategy, event, buyers, grants);
        crew.add(client);
        finished.submit(() -> {
          start.await();
          script.play(client, index);
          return null;
        });
      }
      long begin = System.nanoTime();
      start.countDown();
      try {
        for (int i = 0; i < clients; i++) {
          finished.take().get();
        }
      } catch (ExecutionException e) {
        // Without this the others would wait for the failed client at the barrier forever.
        pool.shutdownNow();
        throw e;
      }
      took = (System.nanoTime() - begin) / 1e9;
    }

    double cpuAfter = rig.storeCpuMicros();
    double othersPercent = others.percent(cpuAfter);

    int doubleClaims = 0;
    for (int seat = 1; seat <= seats; seat++) {
      doubleClaims += Math.max(0, grants.get(seat) - 1);
    }
    return new Result(
        clients,
        took,
        Tape.sorted(crew.stream().map(client -> client.held).toList()),
        Tape.sorted(crew.stream().map(client -> client.refused).toList()),
        doubleClaims,
        crew.stream().mapToInt(client -> client.conflicts).sum(),
        crew.stream().mapToInt(client -> client.deadlocks).sum(),
        rig.roundTrips() - tripsBefore,
        rig.walBytes() - walBefore,
        cpuAfter - cpuBefore,
        othersPercent);
  }

  /** One buyer after another: a buyer may hold only once per event, so a winner is replaced. */
  private static final class Client {

    private final Tape held = new Tape();
    private final Tape refused = new Tape();
    private final Rig rig;
    private final Strategy strategy;
    private final long event;
    private final Queue<UUID> buyers;
    private final AtomicIntegerArray grants;
    private UUID buyer;
    private int conflicts;
    private int deadlocks;

    Client(Rig rig, Strategy strategy, long event, Queue<UUID> buyers, AtomicIntegerArray grants) {
      this.rig = rig;
      this.strategy = strategy;
      this.event = event;
      this.buyers = buyers;
      this.grants = grants;
      this.buyer = nextBuyer();
    }

    Strategy.Answer hold(List<Integer> seats) {
      long begin = System.nanoTime();
      Strategy.Attempt attempt = strategy.hold(buyer, event, seats);
      long took = System.nanoTime() - begin;
      conflicts += attempt.conflicts();
      deadlocks += attempt.deadlocks();
      if (attempt.answer().held()) {
        held.add(took);
        seats.forEach(grants::incrementAndGet);
        buyer = nextBuyer();
      } else {
        refused.add(took);
      }
      return attempt.answer();
    }

    /** Only a broken strategy has more winners than seats and needs buyers beyond the queue. */
    private UUID nextBuyer() {
      UUID next = buyers.poll();
      return next != null ? next : rig.buyers(1).getFirst();
    }
  }
}
