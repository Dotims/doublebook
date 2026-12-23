package dev.doublebook.attacker;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/** Attacks around the clock, one scenario after another. */
final class Bot implements Runnable {

  record Report(
      Instant startedAt, long runs, long attempts, long broken, List<Scenarios.Result> latest) {}

  private final Scenarios scenarios;
  private final long pauseMs;
  private final Instant startedAt = Instant.now();
  private final Map<String, Scenarios.Result> latest = new LinkedHashMap<>();
  private long runs;
  private long attempts;
  private long broken;

  Bot(Scenarios scenarios, long pauseMs) {
    this.scenarios = scenarios;
    this.pauseMs = pauseMs;
  }

  @Override
  public void run() {
    List<Callable<Scenarios.Result>> round =
        List.of(
            () -> scenarios.raceOneSeat(50),
            () -> scenarios.replay(20),
            scenarios::stealHold,
            () -> scenarios.sweep(20, 60));
    while (true) {
      for (Callable<Scenarios.Result> attack : round) {
        try {
          note(attack.call());
          Thread.sleep(pauseMs);
        } catch (InterruptedException e) {
          return;
        } catch (Exception e) {
          System.err.println("Attack could not run: " + e);
        }
      }
    }
  }

  private synchronized void note(Scenarios.Result result) {
    runs++;
    attempts = result.attempts();
    latest.put(result.name(), result);
    if (!result.held()) {
      broken++;
      System.err.println("BROKEN " + result.name() + ": " + result.observed());
    }
  }

  synchronized Report report() {
    return new Report(startedAt, runs, attempts, broken, List.copyOf(latest.values()));
  }
}
