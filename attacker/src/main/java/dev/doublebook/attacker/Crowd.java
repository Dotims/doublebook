package dev.doublebook.attacker;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import tools.jackson.databind.JsonNode;

/** Ordinary visitors of the public sale. Most of them look around, a few buy. */
final class Crowd implements Runnable {

  private static final int CHANCE_TO_BUY = 6;
  private static final int CHANCE_TO_LEAVE_A_HOLD = 3;

  /** Test cards of the payment provider. Most payments simply work. */
  private static final List<String> CARDS = List.of("ok", "ok", "ok", "ok", "slow", "declined");

  private final Api api;
  private final long pauseMs;

  Crowd(Api api, long pauseMs) {
    this.api = api;
    this.pauseMs = pauseMs;
  }

  @Override
  public void run() {
    while (!Thread.currentThread().isInterrupted()) {
      try {
        JsonNode sale = api.sales().body().path(0);
        if (!sale.isMissingNode()) {
          Thread.ofVirtual()
              .start(() -> visit(sale.path("id").asLong(), sale.path("seats").asInt()));
        }
        Thread.sleep(ThreadLocalRandom.current().nextLong(pauseMs / 2, pauseMs * 3 / 2 + 1));
      } catch (InterruptedException e) {
        return;
      } catch (RuntimeException e) {
        // The sale may be restarting. The next visitor tries again.
      }
    }
  }

  private void visit(long sale, int seats) {
    ThreadLocalRandom random = ThreadLocalRandom.current();
    int first = random.nextInt(1, seats + 1);
    List<Integer> wanted = new ArrayList<>();
    for (int seat = first; seat < first + random.nextInt(1, 5) && seat <= seats; seat++) {
      wanted.add(seat);
    }
    Api.Session visitor = api.session();
    Api.Reply hold = api.hold(visitor.token(), sale, wanted, Api.key());
    if (!hold.ok()) {
      return;
    }
    String holdId = hold.body().path("holdId").asString();
    try {
      Thread.sleep(random.nextLong(2_000, 20_000));
    } catch (InterruptedException e) {
      return;
    }
    int choice = random.nextInt(100);
    if (choice < CHANCE_TO_BUY) {
      String card = CARDS.get(random.nextInt(CARDS.size()));
      api.buy(visitor.token(), holdId, card, Api.key());
    } else if (choice >= CHANCE_TO_BUY + CHANCE_TO_LEAVE_A_HOLD) {
      api.release(visitor.token(), holdId);
    }
  }
}
