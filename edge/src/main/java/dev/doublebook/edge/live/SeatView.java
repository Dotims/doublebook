package dev.doublebook.edge.live;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.Callable;

/**
 * The seat map of one event and everyone who watches it.
 *
 * <p>A snapshot from the core and changes from the broker arrive in any order, some of them twice.
 * Every one carries the version of its seat, and the highest version wins.
 */
final class SeatView {

  record Seat(int no, long version, char state) {}

  private final long[] versions;
  private final char[] states;
  private final BitSet changed = new BitSet();
  private final Set<Stream> streams = new HashSet<>();
  private final Object loading = new Object();
  private volatile boolean loaded;
  private boolean retired;
  private long idleSince = System.nanoTime();

  SeatView(int seats) {
    versions = new long[seats + 1];
    states = new char[seats + 1];
    Arrays.fill(states, 'F');
  }

  synchronized void apply(Seat seat) {
    if (seat.no() < 1 || seat.no() >= versions.length || seat.version() <= versions[seat.no()]) {
      return;
    }
    versions[seat.no()] = seat.version();
    if (states[seat.no()] != seat.state()) {
      states[seat.no()] = seat.state();
      changed.set(seat.no());
    }
  }

  /** The first visitor reads the snapshot, everyone who comes at the same time waits for it. */
  void loadOnce(Callable<List<Seat>> snapshot) throws Exception {
    synchronized (loading) {
      if (!loaded) {
        snapshot.call().forEach(this::apply);
        loaded = true;
      }
    }
  }

  /** The snapshot is the first frame, so nothing that happens later can be missed. */
  synchronized boolean open(Stream stream) {
    if (retired) {
      return false;
    }
    if (streams.isEmpty()) {
      changed.clear();
    }
    streams.add(stream);
    return stream.offer(frame("snapshot", "{\"seats\":\"" + states() + "\"}"));
  }

  synchronized void close(Stream stream) {
    streams.remove(stream);
    idleSince = System.nanoTime();
  }

  /** Sends what has changed since the last call, encoded once for everyone. */
  synchronized void tick() {
    if (changed.isEmpty() || streams.isEmpty()) {
      return;
    }
    byte[] frame = frame("seats", changes());
    changed.clear();
    // A stream that cannot keep up ends. The browser opens a new one and starts from a snapshot.
    List<Stream> slow = new ArrayList<>();
    for (Stream stream : streams) {
      if (!stream.offer(frame)) {
        slow.add(stream);
      }
    }
    slow.forEach(streams::remove);
    slow.forEach(Stream::end);
  }

  /** A retired view accepts no more streams, so nobody can watch a view that gets no news. */
  synchronized boolean retireAfter(long idleNanos) {
    retired |= streams.isEmpty() && System.nanoTime() - idleSince > idleNanos;
    return retired;
  }

  synchronized void retireNow() {
    retired = true;
    streams.forEach(Stream::end);
    streams.clear();
  }

  synchronized String states() {
    return new String(states, 1, states.length - 1);
  }

  private String changes() {
    StringJoiner fields = new StringJoiner(",", "{", "}");
    for (char state : new char[] {'F', 'H', 'S'}) {
      StringJoiner seats = new StringJoiner(",", "\"" + state + "\":[", "]");
      changed.stream().filter(no -> states[no] == state).forEach(no -> seats.add(no + ""));
      fields.add(seats.toString());
    }
    return fields.toString();
  }

  static byte[] frame(String event, String data) {
    return ("event: " + event + "\ndata: " + data + "\n\n").getBytes(StandardCharsets.UTF_8);
  }
}
