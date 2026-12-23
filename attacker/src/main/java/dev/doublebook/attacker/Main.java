package dev.doublebook.attacker;

import dev.doublebook.attacker.Scenarios.Outcome;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Runs attack scenarios against your own instance and asks the auditor for the verdict. */
public final class Main {

  private static final Set<String> LOCAL = Set.of("localhost", "127.0.0.1", "[::1]");
  private static final Duration VERDICT_WAIT = Duration.ofSeconds(30);
  private static final Duration PURCHASE_WAIT = Duration.ofSeconds(30);
  private static final int BOT_BUYERS = 50;

  private Main() {}

  static boolean isLocal(URI target) {
    return target.getHost() != null && LOCAL.contains(target.getHost());
  }

  public static void main(String[] args) throws Exception {
    String scenario = args.length > 0 ? args[0] : "all";
    URI target = URI.create(option(args, "--target", "http://localhost:18080"));
    int buyers = Integer.parseInt(option(args, "--buyers", "200"));
    if (target.getHost() == null) {
      System.err.println("--target must be a URL such as http://localhost:18080");
      System.exit(2);
    }
    if (!isLocal(target) && !"yes".equals(System.getenv("DOUBLEBOOK_I_OWN_THE_TARGET"))) {
      System.err.println(
          "Refusing to attack "
              + target.getHost()
              + ". The kit only targets an instance you run."
              + " Set DOUBLEBOOK_I_OWN_THE_TARGET=yes if this host is yours.");
      System.exit(2);
    }

    if (scenario.equals("serve")) {
      serve(args, () -> api(target));
      return;
    }
    Api api = api(target);
    List<Attack> kit = Attack.kit(api, buyers);
    List<Attack> chosen =
        kit.stream().filter(a -> scenario.equals("all") || scenario.equals(a.name())).toList();
    if (chosen.isEmpty()) {
      System.err.println(
          "Unknown scenario. Use: all, serve, "
              + kit.stream().map(Attack::name).collect(Collectors.joining(", ")));
      System.exit(2);
    }

    Verdict.Before before = Verdict.Before.read(api);
    List<Scenarios.Result> results = new ArrayList<>();
    for (Attack attack : chosen) {
      Scenarios.Result result = attack.run();
      System.out.printf(
          "%-21s  %-7s  %s%n",
          result.name(), result.outcome().name().toLowerCase(Locale.ROOT), result.observed());
      results.add(result);
    }
    Verdict verdict = Verdict.await(api, before, VERDICT_WAIT);
    if (!verdict.given()) {
      System.out.println("auditor: no verdict, " + verdict.obstacle());
      System.exit(exitCode(results, 0, false));
    }
    System.out.printf(
        "auditor: %d new violations after %d attempts (requests read: %d, seat events checked: %d,"
            + " last check %.1f s ago)%n",
        verdict.newViolations(),
        results.stream().mapToLong(Scenarios.Result::attempts).sum(),
        verdict.requestsRead(),
        verdict.eventsChecked(),
        verdict.lastCheckSecondsAgo());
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

  private static Api api(URI target) {
    return new Api(target, System.getenv("DOUBLEBOOK_ATTACK_KEY"), PURCHASE_WAIT);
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
  private static void serve(String[] args, Supplier<Api> api) throws Exception {
    // Each has its own client, because the bot counts everything that goes through its one.
    long botPause = Long.parseLong(option(args, "--bot-pause-ms", "10000"));
    Bot bot = new Bot(Attack.kit(api.get(), BOT_BUYERS), botPause);
    Crowd crowd = new Crowd(api.get(), Long.parseLong(option(args, "--crowd-pause-ms", "1000")));
    int port = Integer.parseInt(option(args, "--port", "18084"));
    Service service = new Service(api.get(), bot, port);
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
