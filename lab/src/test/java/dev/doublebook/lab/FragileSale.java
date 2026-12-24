package dev.doublebook.lab;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.AuditorApplication;
import dev.doublebook.auditor.Finding;
import dev.doublebook.core.CoreApplication;
import dev.doublebook.payments.PaymentSim;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** A sale in which everything can break: a service, the database, the broker or the network. */
public final class FragileSale implements AutoCloseable {

  public enum Fault {
    CORE_KILLED,
    DATABASE_KILLED,
    DATABASE_UNREACHABLE,
    DATABASE_SILENT,
    DATABASE_CONNECTIONS_LOST,
    DATABASE_FAR_AWAY,
    BROKER_KILLED,
    PROVIDER_UNREACHABLE,
    PROVIDER_SILENT,
    CLOCK_JUMPS_AHEAD,
    CLOCK_JUMPS_BACK;

    /** How far the clock of the database moves. */
    public Duration clockMoves() {
      return this == CLOCK_JUMPS_AHEAD || this == CLOCK_JUMPS_BACK
          ? Duration.ofSeconds(5)
          : Duration.ZERO;
    }

    public boolean isAboutTheDatabase() {
      return name().startsWith("DATABASE");
    }
  }

  private static final String NAME = "fragile";

  private final Path drafts;
  private final DatabaseServer database = new DatabaseServer();
  private final RealBroker broker = new RealBroker();
  private final PaymentSim provider = PaymentSim.temporary();
  private final Cable toDatabase;
  private final Cable toProvider;
  private final ServiceProcess core;
  private final ServiceProcess auditor;

  /**
   * @param notes where the services write their logs and the auditor its drafts of reports
   */
  public FragileSale(Path notes) throws IOException, InterruptedException {
    drafts = Files.createDirectories(notes.resolve("drafts"));
    database.createDatabase(NAME);
    toDatabase = new Cable(database.port());
    toProvider = new Cable(provider.port());
    String url = "--spring.datasource.url=" + DatabaseServer.url(toDatabase.port(), NAME);
    core =
        new ServiceProcess(
            CoreApplication.class,
            "/api/v1/events",
            notes.resolve("core.log"),
            List.of(
                url,
                "--spring.datasource.password=" + database.corePassword(),
                "--doublebook.token-secret=" + DatabaseServer.random(),
                "--doublebook.outbox.bootstrap-servers=" + broker.address(),
                "--doublebook.payments.provider-url=http://localhost:" + toProvider.port(),
                "--doublebook.payments.provider-key=" + provider.settings().merchantKey(),
                "--doublebook.payments.webhook-secret=" + provider.settings().webhookSecret(),
                "--doublebook.payments.lease=5s",
                "--doublebook.payments.longest-pause=1s",
                "--doublebook.payments.give-up-after=5s"));
    auditor =
        new ServiceProcess(
            AuditorApplication.class,
            "/api/v1/audit/status",
            notes.resolve("auditor.log"),
            List.of(
                url,
                "--spring.datasource.password=" + database.auditorPassword(),
                "--auditor.provider-url=" + provider.url(),
                "--auditor.provider-key=" + provider.settings().auditKey(),
                "--auditor.drafts-dir=" + drafts));
    provider.sendNoticesTo(core.url().resolve("/api/v1/webhooks/payments"));
    core.start();
    auditor.start();
  }

  public URI url() {
    return core.url();
  }

  public URI auditorUrl() {
    return auditor.url();
  }

  public void happens(Fault fault) {
    switch (fault) {
      case CORE_KILLED -> core.kill();
      case DATABASE_KILLED -> database.kill();
      case DATABASE_UNREACHABLE -> toDatabase.unplug();
      case DATABASE_SILENT -> toDatabase.clog();
      case DATABASE_CONNECTIONS_LOST ->
          database.whileStatementsAreInTheAir(NAME, toDatabase::loseConnections);
      case DATABASE_FAR_AWAY -> toDatabase.slowDown(Duration.ofMillis(40));
      case BROKER_KILLED -> broker.kill();
      case PROVIDER_UNREACHABLE -> toProvider.unplug();
      case PROVIDER_SILENT -> toProvider.clog();
      case CLOCK_JUMPS_AHEAD -> moveClock(fault.clockMoves());
      case CLOCK_JUMPS_BACK -> moveClock(fault.clockMoves().negated());
    }
  }

  public void isOver(Fault fault) throws IOException, InterruptedException {
    switch (fault) {
      case CORE_KILLED -> core.start();
      case DATABASE_KILLED -> {
        database.restart();
        toDatabase.leadTo(database.port());
      }
      case BROKER_KILLED -> broker.restart();
      case CLOCK_JUMPS_AHEAD, CLOCK_JUMPS_BACK -> moveClock(Duration.ZERO);
      default -> {
        toDatabase.repair();
        toProvider.repair();
      }
    }
  }

  private void moveClock(Duration away) {
    String function =
        """
        CREATE OR REPLACE FUNCTION db_now() RETURNS timestamptz LANGUAGE sql VOLATILE
        RETURN clock_timestamp() + interval '%d seconds'
        """
            .formatted(away.toSeconds());
    asCore(sql -> sql.sql(function).update());
  }

  /** Purchases that have neither tickets nor their money back. */
  public int openPurchases() {
    return asCore(sql ->
        sql.sql("SELECT count(*) FROM purchase WHERE status LIKE '%PENDING'")
            .query(Integer.class)
            .single());
  }

  /** Changes of seats that the live map has not been told about, half a minute later. */
  public Set<String> missingOnTheMap(long event) {
    Set<String> changes =
        asCore(sql ->
            sql.sql("SELECT seat_no || ':' || seat_version FROM domain_event WHERE event_id = :e")
                .param("e", event)
                .query(String.class)
                .set());
    return broker.missingSeatEvents(event, changes, Duration.ofSeconds(30));
  }

  /**
   * What an auditor finds that starts now, reads everything from the beginning and gives no time to
   * settle a payment.
   */
  public List<Finding> violations() {
    Auditor.Settings settings =
        new Auditor.Settings(
            "",
            provider.url().toString(),
            provider.settings().auditKey(),
            Duration.ZERO,
            drafts,
            Duration.ofSeconds(10));
    try (SingleConnectionDataSource source = database.asAuditor(NAME);
        Auditor fresh = DatabaseServer.auditor(source, settings)) {
      List<Finding> findings = new ArrayList<>();
      // What it finds about money has to be there twice.
      for (int i = 0; i < 3; i++) {
        findings.addAll(fresh.runOnce());
      }
      if (fresh.status().blind() || fresh.status().eventsChecked() == 0) {
        throw new IllegalStateException("The auditor saw nothing: " + fresh.status());
      }
      return findings;
    }
  }

  /** A connection of its own each time, because the one before may not have survived. */
  private <T> T asCore(Function<JdbcClient, T> question) {
    try (SingleConnectionDataSource source = database.asCore(NAME)) {
      return question.apply(JdbcClient.create(source));
    }
  }

  @Override
  public void close() throws IOException {
    core.close();
    auditor.close();
    toProvider.close();
    toDatabase.close();
    provider.close();
    broker.stop();
    database.close();
  }
}
