package dev.doublebook.bench;

import com.sun.management.OperatingSystemMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** What the numbers were measured on, and how busy it was. Reads /proc, so it knows only Linux. */
final class Machine {

  private static final Path STAT = Path.of("/proc/stat");
  private static final double MICROS_PER_TICK = 10_000;

  private Machine() {}

  /** CPU used by everything except this process and the stores, from now until percent(). */
  static final class Meter {

    private static final OperatingSystemMXBean SELF =
        (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();

    private final long[] ticks = cpuTimes();
    private final double ownMicros;

    Meter(double storeCpuMicros) throws IOException {
      ownMicros = storeCpuMicros + SELF.getProcessCpuTime() / 1e3;
    }

    /** Percent of all CPUs, or NaN where Linux counters do not exist. */
    double percent(double storeCpuMicros) throws IOException {
      long[] now = cpuTimes();
      double total = now[0] - ticks[0];
      double busy = total - (now[1] - ticks[1]);
      double own = storeCpuMicros + SELF.getProcessCpuTime() / 1e3 - ownMicros;
      return 100 * Math.max(0, busy - own / MICROS_PER_TICK) / total;
    }
  }

  /** CPU time of a container since it started, or NaN if its cgroup is not visible from here. */
  static double containerCpuMicros(String id) throws IOException {
    for (Path file :
        List.of(
            Path.of("/sys/fs/cgroup/system.slice/docker-" + id + ".scope/cpu.stat"),
            Path.of("/sys/fs/cgroup/docker/" + id + "/cpu.stat"))) {
      if (Files.isReadable(file)) {
        String usage = Files.readAllLines(file).getFirst();
        return Double.parseDouble(usage.substring(usage.indexOf(' ') + 1));
      }
    }
    return Double.NaN;
  }

  static String load() throws IOException {
    Path file = Path.of("/proc/loadavg");
    return Files.exists(file)
        ? String.join(" ", Arrays.copyOf(Files.readString(file).split(" "), 3))
        : "unknown";
  }

  static double load1() throws IOException {
    String load = load();
    return load.equals("unknown") ? Double.NaN : Double.parseDouble(load.split(" ")[0]);
  }

  static String describe() throws IOException {
    Path governor = Path.of("/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor");
    return "%s, %d threads, %s RAM, %s %s, governor %s"
        .formatted(
            line(Path.of("/proc/cpuinfo"), "model name"),
            Files.readAllLines(STAT).stream().filter(cpu -> cpu.matches("cpu\\d+ .*")).count(),
            line(Path.of("/proc/meminfo"), "MemTotal"),
            System.getProperty("os.name"),
            System.getProperty("os.version"),
            Files.exists(governor) ? Files.readString(governor).strip() : "unknown");
  }

  private static String line(Path file, String key) throws IOException {
    return Files.readAllLines(file).stream()
        .filter(line -> line.startsWith(key))
        .map(line -> line.substring(line.indexOf(':') + 1).strip())
        .findFirst()
        .orElse("unknown");
  }

  /** Total and idle time since boot, in ticks. Waiting for a disk counts as idle. */
  private static long[] cpuTimes() throws IOException {
    if (!Files.exists(STAT)) {
      return new long[] {0, 0};
    }
    long[] ticks =
        Arrays.stream(Files.readAllLines(STAT).getFirst().split("\\s+"))
            .skip(1)
            .limit(8)
            .mapToLong(Long::parseLong)
            .toArray();
    return new long[] {Arrays.stream(ticks).sum(), ticks[3] + ticks[4]};
  }
}
