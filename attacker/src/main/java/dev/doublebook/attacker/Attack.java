package dev.doublebook.attacker;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.Scenarios.Result;
import java.util.List;
import java.util.concurrent.Callable;

/** One way to break the sale. */
record Attack(String name, Callable<Result> scenario) {

  /**
   * All of them. Each one goes for a rule in docs/spec/invariants.md.
   *
   * @param buyers how many fight over one seat. The other attacks grow with it
   */
  static List<Attack> kit(Api api, int buyers) {
    SeatScenarios seats = new SeatScenarios(api);
    PaymentScenarios payments = new PaymentScenarios(api);
    int few = Math.clamp(buyers / 10, 2, 10);
    return List.of(
        new Attack("race-one-seat", () -> seats.raceOneSeat(buyers)),
        new Attack("multi-seat-overlap", () -> seats.overlap(Math.min(buyers, 100))),
        new Attack("sweep", () -> seats.sweep(Math.max(2, buyers / 5), buyers)),
        new Attack("replay", () -> seats.replay(Math.min(buyers, 50))),
        new Attack("connection-abort", () -> seats.hangUp(few)),
        new Attack("steal-hold", seats::stealHold),
        new Attack("expired-hold-race", () -> seats.expiredHold(few)),
        new Attack("rehold-loop", seats::reholdLoop),
        new Attack("random-crowd", () -> seats.randomCrowd(Math.clamp(buyers / 5, 4, 20))),
        new Attack("release-while-paying", () -> payments.releaseWhilePaying(few)),
        new Attack("forged-webhook", () -> payments.forgedWebhook(few)),
        new Attack("duplicate-webhook", () -> payments.duplicateWebhook(few)),
        new Attack("out-of-order-webhooks", () -> payments.outOfOrderWebhooks(few)),
        new Attack("late-webhook", payments::lateWebhook),
        new Attack("underpay", () -> payments.underpay(few)),
        new Attack("provider-timeout", () -> payments.providerTimeout(few)));
  }

  /** An attack that could not even run says nothing about the sale. */
  Result run() throws InterruptedException {
    try {
      return scenario.call();
    } catch (InterruptedException e) {
      throw e;
    } catch (Exception e) {
      return new Result(name, 0, "could not run: " + e, Outcome.UNCLEAR);
    }
  }
}
