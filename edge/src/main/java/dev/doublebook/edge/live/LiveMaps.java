package dev.doublebook.edge.live;

import java.time.Duration;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The views of all events that somebody is watching. */
@Component
class LiveMaps {

  /** The feed is not running, so a map could be shown but would not move. */
  static final class NotReady extends Exception {}

  private static final long IDLE_NANOS = Duration.ofMinutes(1).toNanos();

  private final CoreSeats core;
  private final ConcurrentMap<Long, SeatView> views = new ConcurrentHashMap<>();
  private volatile boolean ready;

  LiveMaps(CoreSeats core) {
    this.core = core;
  }

  void apply(long eventId, SeatView.Seat seat) {
    SeatView view = views.get(eventId);
    if (view != null) {
      view.apply(seat);
    }
  }

  void feedReady() {
    ready = true;
  }

  /** Changes may have been missed. Every browser reconnects and starts from a new snapshot. */
  void feedLost() {
    ready = false;
    views.values().forEach(SeatView::retireNow);
    views.clear();
  }

  /** Returns the view the stream is now part of, or null if there is no such event. */
  SeatView open(long eventId, Stream stream) throws Exception {
    while (true) {
      if (!ready) {
        throw new NotReady();
      }
      SeatView view = views.get(eventId);
      if (view == null) {
        OptionalInt seats = core.count(eventId);
        if (seats.isEmpty()) {
          return null;
        }
        // Registered before the snapshot is read, or a change in between would be lost.
        view = views.computeIfAbsent(eventId, id -> new SeatView(seats.getAsInt()));
      }
      view.loadOnce(() -> core.all(eventId));
      if (view.open(stream)) {
        return view;
      }
      views.remove(eventId, view);
    }
  }

  @Scheduled(fixedRateString = "${doublebook.edge.live.tick}")
  void tick() {
    views.values().forEach(SeatView::tick);
  }

  @Scheduled(fixedDelayString = "10s")
  void retireIdle() {
    views.values().removeIf(view -> view.retireAfter(IDLE_NANOS));
  }
}
