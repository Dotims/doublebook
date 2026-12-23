package dev.doublebook.auditor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Replays each seat's events in version order through the seat model. */
final class HistoryAudit {

  private record SeatKey(long eventId, int seatNo) {}

  private static final class Track {
    final SeatModel model = new SeatModel();
    final TreeMap<Long, SeatEvent> waiting = new TreeMap<>();
    long nextVersion = 1;
    Instant gapSince;
  }

  private final Map<SeatKey, Track> seats = new HashMap<>();
  private final Duration gapGrace;
  private long applied;

  HistoryAudit(Duration gapGrace) {
    this.gapGrace = gapGrace;
  }

  List<Finding> accept(List<SeatEvent> events) {
    List<Finding> findings = new ArrayList<>();
    for (SeatEvent event : events) {
      Track track =
          seats.computeIfAbsent(new SeatKey(event.eventId(), event.seatNo()), k -> new Track());
      if (event.seatVersion() < track.nextVersion
          || track.waiting.containsKey(event.seatVersion())) {
        findings.add(
            Finding.brokenBy(
                event,
                "I12",
                "history/version-reused",
                "Seat version " + event.seatVersion() + " appears twice"));
        continue;
      }
      track.waiting.put(event.seatVersion(), event);
      drain(track, findings);
    }
    return findings;
  }

  /** Seats whose next event has been missing for longer than the grace period. */
  List<Finding> gaps(Instant now) {
    List<Finding> findings = new ArrayList<>();
    for (Map.Entry<SeatKey, Track> seat : seats.entrySet()) {
      Track track = seat.getValue();
      if (track.waiting.isEmpty()) {
        track.gapSince = null;
      } else if (track.gapSince == null) {
        track.gapSince = now;
      } else if (Duration.between(track.gapSince, now).compareTo(gapGrace) > 0) {
        findings.add(
            Finding.condition(
                "I12",
                "history/missing-event",
                seat.getKey().eventId(),
                seat.getKey().seatNo(),
                "An event of this seat never arrived",
                "{\"missingVersion\": " + track.nextVersion + "}"));
      }
    }
    return findings;
  }

  /** A deleted event sends nothing more, so its seats need no memory. */
  void forgetAllExcept(Set<Long> events) {
    seats.keySet().removeIf(seat -> !events.contains(seat.eventId()));
  }

  long applied() {
    return applied;
  }

  int seatsTracked() {
    return seats.size();
  }

  private void drain(Track track, List<Finding> findings) {
    while (!track.waiting.isEmpty() && track.waiting.firstKey() == track.nextVersion) {
      SeatEvent next = track.waiting.pollFirstEntry().getValue();
      track.model.apply(next).ifPresent(findings::add);
      track.nextVersion++;
      // A later gap on this seat is a different gap and gets its own grace period.
      track.gapSince = null;
      applied++;
    }
  }
}
