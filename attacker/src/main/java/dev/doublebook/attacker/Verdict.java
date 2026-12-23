package dev.doublebook.attacker;

import java.time.Duration;
import tools.jackson.databind.JsonNode;

/** What the auditor says about one run of the kit, or the reason why it cannot say anything. */
record Verdict(
    String obstacle,
    int newViolations,
    long eventsChecked,
    long requestsRead,
    double lastCheckSecondsAgo) {

  /** The auditor's totals before the attack. They are subtracted from the totals after it. */
  record Before(
      boolean known,
      String startedAt,
      int violations,
      long eventsChecked,
      long requestsRead,
      long requestsMissing) {

    static Before read(Api api) {
      Api.Reply reply = api.auditStatus();
      return new Before(
          reply.ok(),
          reply.body().path("startedAt").asString(""),
          reply.body().path("violations").asInt(0),
          reply.body().path("eventsChecked").asLong(0),
          reply.body().path("wire").path("attempts").asLong(0),
          reply.body().path("wire").path("missing").asLong(0));
    }
  }

  boolean given() {
    return obstacle == null;
  }

  /** Call right after the last attack request. Waits until the auditor has judged all of them. */
  static Verdict await(Api api, Before before, Duration patience) throws InterruptedException {
    if (!before.known()) {
      return none("it could not be reached before the attack");
    }
    long attackEnd = System.nanoTime();
    long enoughChecks = -1;
    while (true) {
      double sinceAttack = (System.nanoTime() - attackEnd) / 1e9;
      Api.Reply status = api.auditStatus();
      JsonNode body = status.body();
      if (status.ok() && enoughChecks < 0) {
        // The first may have begun before the attack was over, and one about money has to repeat.
        enoughChecks = body.path("checksRun").asLong() + 3;
      }
      String obstacle = obstacle(status, before, enoughChecks, sinceAttack);
      if (obstacle == null) {
        return new Verdict(
            null,
            body.path("violations").asInt() - before.violations(),
            body.path("eventsChecked").asLong() - before.eventsChecked(),
            body.path("wire").path("attempts").asLong(0) - before.requestsRead(),
            body.path("secondsSinceLastCheck").asDouble());
      }
      if (System.nanoTime() - attackEnd > patience.toNanos()) {
        return none(obstacle);
      }
      Thread.sleep(200);
    }
  }

  private static String obstacle(
      Api.Reply status, Before before, long enoughChecks, double sinceAttack) {
    JsonNode body = status.body();
    if (!status.ok()) {
      return "it cannot be reached";
    }
    if (!body.path("startedAt").asString("").equals(before.startedAt())) {
      return "it restarted during the attack";
    }
    // Unread events are fine as long as all of them are younger than the attack.
    double oldestUnread =
        body.path("feedLagSeconds").asDouble() + body.path("secondsSinceLastCheck").asDouble();
    if (body.path("feedLagSeconds").asDouble() > 0 && oldestUnread >= sinceAttack) {
      return "it has not read every event of the attack";
    }
    JsonNode requests = body.path("wire");
    long missing = requests.path("missing").asLong(0) - before.requestsMissing();
    if (missing > 0) {
      return missing + " requests are missing from its log";
    }
    if (requests.path("lagSeconds").asDouble(0) >= sinceAttack) {
      return "it has not read every request of the attack";
    }
    if (body.path("money").path("lagSeconds").asDouble(0) >= sinceAttack) {
      return "it has not read the ledger of the payment provider since the attack";
    }
    if (body.path("blind").asBoolean()) {
      return "it is blind";
    }
    return body.path("checksRun").asLong() < enoughChecks ? "it has stopped checking" : null;
  }

  private static Verdict none(String obstacle) {
    return new Verdict(obstacle, 0, 0, 0, 0);
  }
}
