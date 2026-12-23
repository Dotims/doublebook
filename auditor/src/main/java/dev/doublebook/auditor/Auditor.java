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
   * @param wireLogServers the broker with the log of the edges. Empty: answers are not checked
   * @param providerUrl the payment provider. Empty: money is not checked
   * @param providerKey a key that can read the provider's ledger and nothing else
   * @param settleGrace how long a buyer's money may be without tickets or a refund
   * @param draftsDir where the drafts of incident reports go
   * @param gapGrace how long something may be hidden before the auditor calls itself blind
   */
  public record Settings(
      String wireLogServers,
      String providerUrl,
      String providerKey,
      Duration settleGrace,
      Path draftsDir,
      Duration gapGrace) {}

  /**
   * @param blind something is hidden from the auditor for longer than its grace period
   * @param wire what the log of the edges says, or null if the auditor was not given one
   * @param money what the provider's ledger says, or null if the auditor was not given one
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
      WireStatus wire,
      MoneyStatus money) {}

  private static final int EVENTS_PER_PAGE = 5000;
  private static final int FINDINGS_PER_CHECK = 100;

  private final EventFeed feed;
  private final HistoryAudit history;
  private final WireAudit wire;
  private final MoneyAudit money;
  private final List<StateAudit.Check> checks = new ArrayList<>(StateAudit.CHECKS);
  private final StateAudit state;
  private final ViolationStore store;
  private final Duration gapGrace;
  private final Deque<Finding> unstored = new ArrayDeque<>();
  private final Instant startedAt = Instant.now();

  private volatile Instant lastCheckAt;
  private volatile long checksRun;
  private volatile boolean blind;

  public Auditor(DataSource database, Settings settings) {
    JdbcClient jdbc = JdbcClient.create(database);
    TransactionTemplate transaction = new TransactionTemplate(new JdbcTransactionManager(database));
    this.gapGrace = settings.gapGrace();
    this.feed = new EventFeed(jdbc, EVENTS_PER_PAGE);
    this.history = new HistoryAudit(gapGrace);
    this.state = new StateAudit(jdbc);
    this.store = new ViolationStore(jdbc, settings.draftsDir());
    if (settings.wireLogServers().isBlank()) {
      this.wire = null;
    } else {
      this.wire = new WireAudit(settings.wireLogServers(), jdbc, transaction, gapGrace);
      this.checks.addAll(WireAudit.CHECKS);
    }
    if (settings.providerUrl().isBlank()) {
      this.money = null;
    } else {
      ProviderLedger provider = new ProviderLedger(settings.providerUrl(), settings.providerKey());
      this.money = new MoneyAudit(provider, jdbc, transaction, state, settings.settleGrace());
    }
  }

  /** One full check: new events through the seat model, new answers and money, then queries. */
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
    if (money != null) {
      money.read();
    }
    List<Finding> conditions = new ArrayList<>(history.gaps(now));
    blind =
        !conditions.isEmpty()
            || feed.lag().compareTo(gapGrace) > 0
            || wire != null && wire.lag().compareTo(gapGrace) > 0
            || money != null && money.lag().compareTo(gapGrace) > 0;
    conditions.addAll(
        state.run(checks, wire == null ? Map.of() : wire.parameters(), FINDINGS_PER_CHECK));
    if (money != null) {
      conditions.addAll(money.run(store::isOpen));
    }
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
        checks.size() + (money == null ? 0 : MoneyAudit.CHECKS.size()),
        store.count(),
        blind,
        feed.lag().toMillis() / 1000.0,
        wire == null ? null : wire.status(),
        money == null ? null : money.status());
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
