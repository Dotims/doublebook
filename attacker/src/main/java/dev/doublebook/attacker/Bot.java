package dev.doublebook.attacker;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.Scenarios.Result;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/** Attacks around the clock, one scenario after another. */
final class Bot implements Runnable {

  /**
   * @param runs attacks that ended with a clear result
   * @param attempts requests sent in those attacks
   * @param unclear attacks that say nothing, because the sale did not answer
   */
  record Report(
      Instant startedAt,
      long runs,
      long attempts,
      long broken,
      long unclear,
      List<Result> latest) {}

  private record Attack(String name, Callable<Result> run) {}

  private final List<Attack> round;
  private final long pauseMs;
  private final Instant startedAt = Instant.now();
  private final Map<String, Result> latest = new LinkedHashMap<>();
  private long runs;
  private long attempts;
  private long broken;
  private long unclear;

  Bot(Scenarios scenarios, long pauseMs) {
    this.pauseMs = pauseMs;
    this.round =
        List.of(
            new Attack("race-one-seat", () -> scenarios.raceOneSeat(50)),
            new Attack("replay", () -> scenarios.replay(20)),
            new Attack("steal-hold", scenarios::stealHold),
            new Attack("sweep", () -> scenarios.sweep(20, 60)));
  }

  @Override
  public void run() {
    try {
      while (true) {
        for (Attack attack : round) {
          note(resultOf(attack));
          Thread.sleep(pauseMs);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static Result resultOf(Attack attack) throws InterruptedException {
    try {
      return attack.run().call();
    } catch (InterruptedException e) {
      throw e;
    } catch (Exception e) {
      return new Result(attack.name(), 0, "could not run: " + e, Outcome.UNCLEAR);
    }
  }

  private synchronized void note(Result result) {
    latest.put(result.name(), result);
    if (result.outcome() != Outcome.HELD) {
      System.err.println(result.outcome() + " " + result.name() + ": " + result.observed());
    }
    if (result.outcome() == Outcome.UNCLEAR) {
      unclear++;
      return;
    }
    runs++;
    attempts += result.attempts();
    if (result.outcome() == Outcome.BROKEN) {
      broken++;
    }
  }

  synchronized Report report() {
    return new Report(startedAt, runs, attempts, broken, unclear, List.copyOf(latest.values()));
  }
}
