package dev.doublebook.bench;

import java.util.Arrays;
import java.util.List;

/** Response times of one client, in nanoseconds. Not shared between threads. */
final class Tape {

  private long[] data = new long[256];
  private int size;

  void add(long nanos) {
    if (size == data.length) {
      data = Arrays.copyOf(data, size * 2);
    }
    data[size++] = nanos;
  }

  static long[] sorted(List<Tape> tapes) {
    long[] all = new long[tapes.stream().mapToInt(tape -> tape.size).sum()];
    int at = 0;
    for (Tape tape : tapes) {
      System.arraycopy(tape.data, 0, all, at, tape.size);
      at += tape.size;
    }
    Arrays.sort(all);
    return all;
  }

  /** Nearest rank, in milliseconds. NaN when nothing was recorded. */
  static double percentile(long[] sorted, double share) {
    return sorted.length == 0
        ? Double.NaN
        : sorted[Math.max(0, (int) Math.ceil(share * sorted.length) - 1)] / 1e6;
  }
}
