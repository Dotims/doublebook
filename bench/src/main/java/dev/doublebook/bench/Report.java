package dev.doublebook.bench;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/** Rows for the CSV file and tables of medians for people. */
final class Report {

  record Row(
      String time,
      int rep,
      String situation,
      String strategy,
      int clients,
      double seconds,
      int held,
      int refused,
      int doubleClaims,
      int conflicts,
      int deadlocks,
      double heldP50,
      double heldP95,
      double heldP99,
      double refusedP50,
      double refusedP95,
      double refusedP99,
      double roundTripsPerRequest,
      double walKbPerRequest,
      double storeCpuMicrosPerRequest,
      double otherCpuPercent,
      double load1) {

    static Row of(
        String time,
        int rep,
        String situation,
        String strategy,
        Situations.Result r,
        double load1) {
      int requests = r.held().length + r.refused().length;
      return new Row(
          time,
          rep,
          situation,
          strategy,
          r.clients(),
          r.seconds(),
          r.held().length,
          r.refused().length,
          r.doubleClaims(),
          r.conflicts(),
          r.deadlocks(),
          Tape.percentile(r.held(), 0.50),
          Tape.percentile(r.held(), 0.95),
          Tape.percentile(r.held(), 0.99),
          Tape.percentile(r.refused(), 0.50),
          Tape.percentile(r.refused(), 0.95),
          Tape.percentile(r.refused(), 0.99),
          (double) r.roundTrips() / requests,
          r.walBytes() / 1024.0 / requests,
          r.storeCpuMicros() / requests,
          r.othersPercent(),
          load1);
    }

    double holdsPerSecond() {
      return held / seconds;
    }

    double refusalsPerSecond() {
      return refused / seconds;
    }

    String csv() {
      return String.join(
          ",",
          time,
          Integer.toString(rep),
          situation,
          strategy,
          Integer.toString(clients),
          number(seconds, 3),
          Integer.toString(held),
          Integer.toString(refused),
          Integer.toString(doubleClaims),
          Integer.toString(conflicts),
          Integer.toString(deadlocks),
          number(heldP50, 3),
          number(heldP95, 3),
          number(heldP99, 3),
          number(refusedP50, 3),
          number(refusedP95, 3),
          number(refusedP99, 3),
          number(roundTripsPerRequest, 2),
          number(walKbPerRequest, 2),
          number(storeCpuMicrosPerRequest, 0),
          number(otherCpuPercent, 1),
          number(load1, 2));
    }
  }

  static final String CSV_HEADER =
      "time,rep,situation,strategy,clients,seconds,held,refused,double_claims,conflicts,deadlocks,"
          + "held_p50_ms,held_p95_ms,held_p99_ms,refused_p50_ms,refused_p95_ms,refused_p99_ms,"
          + "round_trips_per_request,wal_kb_per_request,store_cpu_us_per_request,"
          + "other_cpu_percent,load1";

  private Report() {}

  static String markdown(List<Row> rows, List<String> strategies) {
    StringBuilder out = new StringBuilder();
    for (String situation : rows.stream().map(Row::situation).distinct().toList()) {
      out.append("### ").append(situation).append("\n\n");
      out.append(
          "| Strategy | Holds/s | Refusals/s | Held p50 | Held p95 | Refused p50 | Refused p95 "
              + "| Round trips | WAL | Store CPU | Retries | Double claims |\n");
      out.append("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
      for (String strategy : strategies) {
        List<Row> cell =
            rows.stream()
                .filter(r -> r.situation().equals(situation) && r.strategy().equals(strategy))
                .toList();
        if (cell.isEmpty()) {
          continue;
        }
        out.append("| `").append(strategy).append("` | ");
        out.append(spread(cell, Row::holdsPerSecond, 0)).append(" | ");
        out.append(spread(cell, Row::refusalsPerSecond, 0)).append(" | ");
        out.append(spread(cell, Row::heldP50, 1)).append(" | ");
        out.append(spread(cell, Row::heldP95, 1)).append(" | ");
        out.append(spread(cell, Row::refusedP50, 1)).append(" | ");
        out.append(spread(cell, Row::refusedP95, 1)).append(" | ");
        out.append(median(cell, Row::roundTripsPerRequest, 1)).append(" | ");
        out.append(median(cell, Row::walKbPerRequest, 2)).append(" KB | ");
        out.append(spread(cell, Row::storeCpuMicrosPerRequest, 0)).append(" us | ");
        out.append(cell.stream().mapToInt(r -> r.conflicts() + r.deadlocks()).sum()).append(" | ");
        out.append(cell.stream().mapToInt(Row::doubleClaims).sum()).append(" |\n");
      }
      out.append('\n');
    }
    return out.toString();
  }

  /** Median, then the lowest and the highest repetition. */
  private static String spread(List<Row> cell, ToDoubleFunction<Row> value, int digits) {
    double[] sorted = cell.stream().mapToDouble(value).filter(v -> !Double.isNaN(v)).toArray();
    Arrays.sort(sorted);
    if (sorted.length == 0 || sorted[sorted.length - 1] == 0) {
      return "-";
    }
    return median(cell, value, digits)
        + " ("
        + number(sorted[0], digits)
        + " to "
        + number(sorted[sorted.length - 1], digits)
        + ")";
  }

  private static String median(List<Row> cell, ToDoubleFunction<Row> value, int digits) {
    double[] sorted = cell.stream().mapToDouble(value).sorted().toArray();
    int middle = sorted.length / 2;
    return number(
        sorted.length % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2,
        digits);
  }

  static String number(double value, int digits) {
    return Double.isNaN(value) ? "" : String.format(Locale.ROOT, "%." + digits + "f", value);
  }
}
