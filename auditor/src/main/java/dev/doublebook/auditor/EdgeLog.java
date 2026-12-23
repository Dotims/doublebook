package dev.doublebook.auditor;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * What is known about the log of one edge. The edge numbers its attempts from 1, and every second
 * it writes how many there are. So the auditor can tell what it has not seen.
 */
@JsonAutoDetect(
    fieldVisibility = Visibility.ANY,
    getterVisibility = Visibility.NONE,
    isGetterVisibility = Visibility.NONE)
final class EdgeLog {

  /** What the edge says it has recorded, until the auditor has read all of it. */
  record Claim(long count, Instant at, boolean last, Instant readAt) {}

  /** An edge that writes nothing for so long is taken for dead. */
  private static final Duration SILENCE = Duration.ofSeconds(60);

  private long complete;
  private SortedSet<Long> ahead = new TreeSet<>();
  private List<Claim> claims = new ArrayList<>();
  private Instant completeUntil;
  private Instant heardAt;
  private Instant lossAt;
  private boolean closed;
  private boolean lost;

  private long missing;
  private long attempts;
  private long granted;
  private long refused;
  private long unanswered;
  private long unchecked;

  void read(WireEntry.Count count, Instant now) {
    if (completeUntil != null && !count.at().isAfter(completeUntil)) {
      return;
    }
    hear(now);
    claims.add(new Claim(count.count(), count.at(), count.last(), now));
    confirm();
  }

  /**
   * @return false if this number was read before, or given up. The broker may show a line again
   *     after it lost others.
   */
  boolean read(WireEntry.Attempt attempt, Instant now) {
    if (attempt.seq() <= complete || !ahead.add(attempt.seq())) {
      return false;
    }
    hear(now);
    advance();
    confirm();
    if (attempt.aboutSeats()) {
      attempts++;
      if (attempt.status() >= 200 && attempt.status() < 300) {
        granted++;
      } else if (attempt.status() >= 400 && attempt.status() < 500) {
        refused++;
      } else {
        unanswered++;
      }
    }
    return true;
  }

  /**
   * To be called when nothing is left to read. What is missing now gets only a little more time.
   */
  void settle(Instant now, Duration grace) {
    claims.stream()
        .filter(claim -> claim.readAt().plus(grace).isBefore(now))
        .max(Comparator.comparingLong(Claim::count))
        .ifPresent(claim -> giveUp(claim.count(), claim.at()));
    if (isOpen() && heardAt.plus(SILENCE).isBefore(now)) {
      giveUp(ahead.isEmpty() ? complete : ahead.last(), now);
      lost = true;
    }
  }

  void addUnchecked(long answers) {
    unchecked += answers;
  }

  /** False once the edge has closed its log or has died. */
  boolean isOpen() {
    return !closed && !lost;
  }

  boolean isLost() {
    return lost;
  }

  /** Everything that happened at this edge before this moment has been read or given up. */
  Instant completeUntil() {
    return completeUntil;
  }

  /** No attempt later than this has been given up. Null if none ever was. */
  Instant lossAt() {
    return lossAt;
  }

  long missing() {
    return missing;
  }

  long attempts() {
    return attempts;
  }

  long granted() {
    return granted;
  }

  long refused() {
    return refused;
  }

  long unanswered() {
    return unanswered;
  }

  long unchecked() {
    return unchecked;
  }

  private void hear(Instant now) {
    heardAt = now;
    lost = false;
  }

  private void advance() {
    while (ahead.remove(complete + 1)) {
      complete++;
    }
  }

  private void confirm() {
    for (Iterator<Claim> i = claims.iterator(); i.hasNext(); ) {
      Claim claim = i.next();
      if (claim.count() <= complete) {
        completeUntil = later(completeUntil, claim.at());
        closed |= claim.last();
        i.remove();
      }
    }
  }

  private void giveUp(long number, Instant at) {
    SortedSet<Long> read = ahead.headSet(number + 1);
    missing += number - complete - read.size();
    read.clear();
    complete = number;
    lossAt = later(lossAt, at);
    advance();
    confirm();
  }

  private static Instant later(Instant one, Instant other) {
    return one == null || one.isBefore(other) ? other : one;
  }
}
