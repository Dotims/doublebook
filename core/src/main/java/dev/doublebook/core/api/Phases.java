package dev.doublebook.core.api;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Where a request spent its time. The attack console uses this to show why a buyer lost. */
public final class Phases {

  static final ScopedValue<Phases> CURRENT = ScopedValue.newInstance();

  private final Instant start = Instant.now();
  private final Map<String, Long> nanos = new LinkedHashMap<>();
  private long last = System.nanoTime();

  /** Ends a phase. Everything since the previous mark belongs to it. */
  public static void mark(String phase) {
    if (CURRENT.isBound()) {
      CURRENT.get().add(phase);
    }
  }

  private void add(String phase) {
    long now = System.nanoTime();
    nanos.merge(phase, now - last, Long::sum);
    last = now;
  }

  boolean isEmpty() {
    return nanos.isEmpty();
  }

  /** The value of a Server-Timing header, which browsers show in their developer tools. */
  String header() {
    return nanos.entrySet().stream()
        .map(e -> String.format(Locale.ROOT, "%s;dur=%.3f", e.getKey(), e.getValue() / 1e6))
        .collect(Collectors.joining(", ", "start;desc=\"" + start + "\", ", ""));
  }
}
