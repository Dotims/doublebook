package dev.doublebook.auditor;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The judge. It needs only a connection with the auditor role, no Spring context. */
public final class Auditor implements AutoCloseable {

  /**
   * @param blind something is hidden from the auditor for longer than its grace period
   * @param wire what the log of the edges says, or null if the auditor was not given one
   */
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
      double feedLagSeconds,
      WireStatus wire) {}

  private static final int EVENTS_PER_PAGE = 5000;

  private final EventFeed feed;
  private final HistoryAudit history;
  private final WireAudit wire;
  private final List<StateAudit.Check> checks = new ArrayList<>(StateAudit.CHECKS);
  private final StateAudit state;
  private final ViolationStore store;
  private final Duration gapGrace;
  private final Deque<Finding> unstored = new ArrayDeque<>();
  private final Instant startedAt = Instant.now();

  private volatile Instant lastCheckAt;
  private volatile long checksRun;
  private volatile boolean blind;

  /**
   * @param wireLogServers the broker with the log of the edges. Without one, only the database is
   *     checked
   */
  public Auditor(DataSource database, String wireLogServers, Path draftsDir, Duration gapGrace) {
    JdbcClient jdbc = JdbcClient.create(database);
    this.feed = new EventFeed(jdbc, EVENTS_PER_PAGE);
    this.history = new HistoryAudit(gapGrace);
    if (wireLogServers.isBlank()) {
      this.wire = null;
    } else {
      TransactionTemplate transaction =
          new TransactionTemplate(new JdbcTransactionManager(database));
      this.wire = new WireAudit(wireLogServers, jdbc, transaction, gapGrace);
      this.checks.addAll(WireAudit.CHECKS);
    }
    this.state = new StateAudit(jdbc, checks);
    this.store = new ViolationStore(jdbc, draftsDir);
    this.gapGrace = gapGrace;
  }

  /** One full check: new events through the seat model, new answers, then every query. */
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
    if (wire != null) {
      wire.read();
    }
    List<Finding> conditions = new ArrayList<>(history.gaps(now));
    blind =
        !conditions.isEmpty()
            || feed.lag().compareTo(gapGrace) > 0
            || wire != null && wire.lag().compareTo(gapGrace) > 0;
    conditions.addAll(state.run(wire == null ? Map.of() : wire.parameters()));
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
        checks.size(),
        store.count(),
        blind,
        feed.lag().toMillis() / 1000.0,
        wire == null ? null : wire.status());
  }

  public List<ViolationStore.Violation> violations() {
    return store.all();
  }

  @Override
  public synchronized void close() {
    if (wire != null) {
      wire.close();
    }
  }
}
