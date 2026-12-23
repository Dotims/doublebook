package dev.doublebook.auditor;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The judge. It needs only a connection with the auditor role, no Spring context. */
public final class Auditor {

  public record Status(
      Instant startedAt,
      Instant lastCheckAt,
      Double secondsSinceLastCheck,
      long checksRun,
      long eventsChecked,
      int seatsTracked,
      int stateChecks,
      int violations,
      boolean blind,
      double feedLagSeconds) {}

  private static final int EVENTS_PER_PAGE = 5000;

  private final EventFeed feed;
  private final HistoryAudit history;
  private final StateAudit state;
  private final ViolationStore store;
  private final Duration gapGrace;
  private final Deque<Finding> unstored = new ArrayDeque<>();
  private final Instant startedAt = Instant.now();

  private volatile Instant lastCheckAt;
  private volatile long checksRun;
  private volatile boolean blind;

  public Auditor(JdbcClient jdbc, Path draftsDir, Duration gapGrace) {
    this.feed = new EventFeed(jdbc, EVENTS_PER_PAGE);
    this.history = new HistoryAudit(gapGrace);
    this.state = new StateAudit(jdbc);
    this.store = new ViolationStore(jdbc, draftsDir);
    this.gapGrace = gapGrace;
  }

  /** One full check: new events through the seat model, then every state query. */
  public synchronized List<Finding> runOnce() {
    Instant now = Instant.now();
    List<Finding> fresh = new ArrayList<>();
    storeBrokenEvents(fresh);
    feed.poll(page -> {
      unstored.addAll(history.accept(page));
      storeBrokenEvents(fresh);
    });
    // Asked after the events were read, so a new sale is never mistaken for a deleted one.
    history.forgetAllExcept(state.events());
    List<Finding> conditions = new ArrayList<>(history.gaps(now));
    blind = !conditions.isEmpty() || feed.lag().compareTo(gapGrace) > 0;
    conditions.addAll(state.run());
    fresh.addAll(store.update(conditions));
    lastCheckAt = Instant.now();
    checksRun++;
    store.writeDrafts();
    return fresh;
  }

  private void storeBrokenEvents(List<Finding> fresh) {
    while (!unstored.isEmpty()) {
      Finding finding = unstored.getFirst();
      if (store.record(finding)) {
        fresh.add(finding);
      }
      // Only now, because an event is read once and a failed write must not lose what it showed.
      unstored.removeFirst();
    }
  }

  public Status status() {
    Instant last = lastCheckAt;
    return new Status(
        startedAt,
        last,
        last == null ? null : Duration.between(last, Instant.now()).toMillis() / 1000.0,
        checksRun,
        history.applied(),
        history.seatsTracked(),
        StateAudit.CHECKS.size(),
        store.count(),
        blind,
        feed.lag().toMillis() / 1000.0);
  }

  public List<ViolationStore.Violation> violations() {
    return store.all();
  }
}
