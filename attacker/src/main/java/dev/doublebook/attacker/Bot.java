package dev.doublebook.attacker;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.Scenarios.Result;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Attacks around the clock, one scenario after another. */
final class Bot implements Runnable {

  /**
   * @param runs attacks that ended with a clear result
   * @param attempts requests to hold, buy or give back a seat in those attacks
   * @param unclear attacks that say nothing, because the sale did not answer
   */
  record Report(
      Instant startedAt,
      long runs,
      long attempts,
      long broken,
      long unclear,
      List<Result> latest) {}

  private final List<Attack> round;
  private final long pauseMs;
  private final Instant startedAt = Instant.now();
  private final Map<String, Result> latest = new LinkedHashMap<>();
  private long runs;
  private long attempts;
  private long broken;
  private long unclear;

  Bot(List<Attack> round, long pauseMs) {
    this.round = round;
    this.pauseMs = pauseMs;
  }

  @Override
  public void run() {
    try {
      while (true) {
        for (Attack attack : round) {
          note(attack.run());
          Thread.sleep(pauseMs);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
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
