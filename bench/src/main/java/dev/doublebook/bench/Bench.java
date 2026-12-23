package dev.doublebook.bench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Plays every sale situation with every claim strategy and writes runs.csv, environment.txt and
 * summary.md. Run it from the root of the repository.
 */
public final class Bench {

  private Bench() {}

  public static void main(String[] args) throws Exception {
    Path out = Path.of(option(args, "--out", "build/bench"));
    int reps = Integer.parseInt(option(args, "--reps", "3"));
    double seconds = Double.parseDouble(option(args, "--seconds", "1"));
    List<String> situations = chosen(option(args, "--situations", ""), Situations.NAMES);
    Path root = Path.of("").toAbsolutePath();
    if (!Files.exists(root.resolve("deploy/postgres/init.sql"))) {
      System.err.println("Run it from the root of the repository");
      System.exit(2);
    }

    Files.createDirectories(out);
    List<Report.Row> rows = new ArrayList<>();
    List<String> names;
    String loadBefore = Machine.load();
    try (Rig rig = new Rig(root);
        BufferedWriter csv = Files.newBufferedWriter(out.resolve("runs.csv"))) {
      List<Strategy> all = rig.strategies();
      names =
          chosen(option(args, "--strategies", ""), all.stream().map(each -> each.name).toList());
      List<Strategy> strategies =
          new ArrayList<>(all.stream().filter(each -> names.contains(each.name)).toList());
      csv.write(Report.CSV_HEADER + "\n");

      Situations warmUp = new Situations(rig, 0.3);
      for (Strategy strategy : strategies) {
        warmUp.play("no-contention", strategy);
        warmUp.play("taken-seat", strategy);
        System.out.println("warmed up " + strategy.name);
      }

      Situations measured = new Situations(rig, seconds);
      for (int rep = 1; rep <= reps; rep++) {
        // A new order every time, so slow drift of the machine does not favour one strategy.
        Collections.shuffle(strategies, new Random(rep));
        for (String situation : situations) {
          for (Strategy strategy : strategies) {
            // Once is enough to show that the count of double claims works.
            if (strategy.name.equals(Rig.CONTROL) && rep > 1) {
              continue;
            }
            Situations.Result result = measured.play(situation, strategy);
            String now = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
            Report.Row row =
                Report.Row.of(now, rep, situation, strategy.name, result, Machine.load1());
            rows.add(row);
            csv.write(row.csv() + "\n");
            csv.flush();
            System.out.println(row.csv());
          }
        }
      }
      Files.writeString(
          out.resolve("environment.txt"), environment(rig, reps, seconds, rows, loadBefore));
    }
    String summary = Report.markdown(rows, names);
    Files.writeString(out.resolve("summary.md"), summary);
    System.out.println("\n" + summary);
    System.exit(0);
  }

  private static String environment(
      Rig rig, int reps, double seconds, List<Report.Row> rows, String loadBefore)
      throws IOException {
    double[] others = rows.stream().mapToDouble(Report.Row::otherCpuPercent).sorted().toArray();
    return """
    date:             %s
    machine:          %s
    versions:         %s
    postgres limits:  %s
    redis limits:     %s
    bench process:    %d CPUs available to the JVM, heap %d MB
    connection pool:  %d
    repetitions:      %d, timed situations run for %s s each
    load average:     %s before, %s after
    other programs:   %s %% of all CPUs in the median run, %s to %s %%
    """
        .formatted(
            OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS),
            Machine.describe(),
            rig.versions(),
            Rig.POSTGRES_LIMITS,
            Rig.REDIS_LIMITS,
            Runtime.getRuntime().availableProcessors(),
            Runtime.getRuntime().maxMemory() / 1024 / 1024,
            Rig.POOL,
            reps,
            Report.number(seconds, 1),
            loadBefore,
            Machine.load(),
            Report.number(others[others.length / 2], 0),
            Report.number(others[0], 0),
            Report.number(others[others.length - 1], 0));
  }

  private static List<String> chosen(String list, List<String> all) {
    if (list.isEmpty()) {
      return all;
    }
    List<String> names = List.of(list.split(","));
    if (!all.containsAll(names)) {
      throw new IllegalArgumentException("Choose from " + all);
    }
    return names;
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
