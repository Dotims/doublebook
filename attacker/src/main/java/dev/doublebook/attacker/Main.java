package dev.doublebook.attacker;

import dev.doublebook.attacker.Scenarios.Outcome;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Runs attack scenarios against your own instance and asks the auditor for the verdict. */
public final class Main {

  private static final Set<String> LOCAL = Set.of("localhost", "127.0.0.1", "[::1]");
  private static final Duration VERDICT_WAIT = Duration.ofSeconds(30);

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

    Api api = new Api(core, auditor, System.getenv("DOUBLEBOOK_ATTACK_KEY"));
    Scenarios scenarios = new Scenarios(api);
    if (scenario.equals("serve")) {
      serve(args, api, scenarios);
      return;
    }
    Verdict.Before before = Verdict.Before.read(api);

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
      System.err.println(
          "Unknown scenario. Use: all, race-one-seat, replay, steal-hold, sweep, serve");
      System.exit(2);
    }
    Verdict verdict = Verdict.await(api, before, VERDICT_WAIT);

    long attempts = 0;
    for (Scenarios.Result result : results) {
      System.out.printf(
          "%-14s %-7s  %s%n",
          result.name(), result.outcome().name().toLowerCase(Locale.ROOT), result.observed());
      attempts += result.attempts();
    }
    if (!verdict.given()) {
      System.out.println("auditor        no verdict: " + verdict.obstacle());
      System.exit(exitCode(results, 0, false));
    }
    System.out.printf(
        "auditor        %d new violations after %d attempts (events checked: %d, last check %.1f s"
            + " ago)%n",
        verdict.newViolations(), attempts, verdict.eventsChecked(), verdict.lastCheckSecondsAgo());
    if (verdict.newViolations() > 0) {
      for (var violation : api.auditViolations().body()) {
        System.out.printf(
            "  %s %s: %s (%s)%n",
            violation.path("invariant").asString(),
            violation.path("subject").asString(),
            violation.path("message").asString(),
            violation.path("checkId").asString());
      }
    }
    System.exit(exitCode(results, verdict.newViolations(), true));
  }

  /** 1 if anything was broken, 3 if something could not be judged, 0 only if every rule held. */
  static int exitCode(List<Scenarios.Result> results, int violations, boolean audited) {
    if (violations > 0 || results.stream().anyMatch(r -> r.outcome() == Outcome.BROKEN)) {
      return 1;
    }
    boolean allHeld = results.stream().allMatch(r -> r.outcome() == Outcome.HELD);
    return audited && allHeld ? 0 : 3;
  }

  /** Races on request, the bot and a few ordinary visitors, for as long as the process runs. */
  private static void serve(String[] args, Api api, Scenarios scenarios) throws Exception {
    Bot bot = new Bot(scenarios, Long.parseLong(option(args, "--bot-pause-ms", "10000")));
    Crowd crowd = new Crowd(api, Long.parseLong(option(args, "--crowd-pause-ms", "1000")));
    int port = Integer.parseInt(option(args, "--port", "18084"));
    Service service = new Service(api, bot, port);
    System.out.println("listening on " + service.start());
    service.raceOnce(120);
    Thread.ofVirtual().start(crowd);
    bot.run();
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
