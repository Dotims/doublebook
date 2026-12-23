package dev.doublebook.attacker;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Runs attack scenarios against your own instance and asks the auditor for the verdict. */
public final class Main {

  private static final Set<String> LOCAL = Set.of("localhost", "127.0.0.1", "[::1]");

  private Main() {}

  static boolean isLocal(URI target) {
    return target.getHost() != null && LOCAL.contains(target.getHost());
  }

  public static void main(String[] args) throws Exception {
    String scenario = args.length > 0 ? args[0] : "all";
    URI core = URI.create(option(args, "--target", "http://localhost:18081"));
    URI auditor = URI.create(option(args, "--auditor", "http://localhost:18082"));
    int buyers = Integer.parseInt(option(args, "--buyers", "200"));
    if (core.getHost() == null || auditor.getHost() == null) {
      System.err.println("--target and --auditor must be URLs such as http://localhost:18081");
      System.exit(2);
    }
    if (!isLocal(core) && !"yes".equals(System.getenv("DOUBLEBOOK_I_OWN_THE_TARGET"))) {
      System.err.println(
          "Refusing to attack "
              + core.getHost()
              + ". The kit only targets an instance you run."
              + " Set DOUBLEBOOK_I_OWN_THE_TARGET=yes if this host is yours.");
      System.exit(2);
    }

    Api api = new Api(core, auditor);
    Scenarios scenarios = new Scenarios(api);
    Api.Reply start = api.auditStatus();
    int before = start.body().path("violations").asInt(-1);
    long eventsBefore = start.body().path("eventsChecked").asLong(0);

    List<Scenarios.Result> results = new ArrayList<>();
    if (scenario.equals("all") || scenario.equals("race-one-seat")) {
      results.add(scenarios.raceOneSeat(buyers));
    }
    if (scenario.equals("all") || scenario.equals("replay")) {
      results.add(scenarios.replay(Math.min(buyers, 50)));
    }
    if (scenario.equals("all") || scenario.equals("steal-hold")) {
      results.add(scenarios.stealHold());
    }
    if (scenario.equals("all") || scenario.equals("sweep")) {
      results.add(scenarios.sweep(40, buyers));
    }
    if (results.isEmpty()) {
      System.err.println("Unknown scenario. Use: all, race-one-seat, replay, steal-hold, sweep");
      System.exit(2);
    }

    boolean allHeld = true;
    long attempts = 0;
    for (Scenarios.Result result : results) {
      System.out.printf(
          "%-14s %s  %s%n", result.name(), result.held() ? "held  " : "BROKEN", result.observed());
      allHeld &= result.held();
      attempts = result.attempts();
    }

    // Two more full checks: the first may have begun before the last attack transaction committed.
    Api.Reply status = api.auditStatus();
    long verdictAt = status.body().path("checksRun").asLong(0) + 2;
    for (int i = 0; i < 150 && status.body().path("checksRun").asLong(0) < verdictAt; i++) {
      Thread.sleep(200);
      status = api.auditStatus();
    }
    boolean judged =
        before >= 0
            && status.ok()
            && status.body().path("checksRun").asLong(0) >= verdictAt
            && !status.body().path("blind").asBoolean();
    if (!judged) {
      System.out.println("auditor        no verdict: it is unreachable, stalled or blind");
      System.exit(3);
    }
    int after = status.body().path("violations").asInt();
    System.out.printf(
        "auditor        %d new violations after %d attempts (events checked: %d, last check %.1f s ago, blind: %s)%n",
        after - before,
        attempts,
        status.body().path("eventsChecked").asLong() - eventsBefore,
        status.body().path("secondsSinceLastCheck").asDouble(),
        status.body().path("blind").asBoolean());
    if (after > before) {
      for (var violation : api.auditViolations().body()) {
        System.out.printf(
            "  %s %s: %s (%s)%n",
            violation.path("invariant").asString(),
            violation.path("subject").asString(),
            violation.path("message").asString(),
            violation.path("checkId").asString());
      }
    }
    System.exit(allHeld && after == before ? 0 : 1);
  }

  private static String option(String[] args, String name, String fallback) {
    for (int i = 0; i < args.length - 1; i++) {
      if (args[i].equals(name)) {
        return args[i + 1];
      }
    }
    return fallback;
  }
}
