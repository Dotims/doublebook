package dev.doublebook.lab;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.core.CoreApplication;
import dev.doublebook.payments.PaymentSim;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A database of its own for each test, set up by the init script and with the roles of the real
 * one.
 */
public final class RealDatabase {

  private static final AtomicInteger COUNT = new AtomicInteger();
  private static final DatabaseServer SERVER = new DatabaseServer();
  private static final PaymentSim PROVIDER = startProvider();

  private final String url;
  private final DataSource core;
  private final DataSource auditor;

  public RealDatabase() {
    String name = "test_" + COUNT.incrementAndGet();
    SERVER.createDatabase(name);
    url = DatabaseServer.url(SERVER.port(), name);
    core = SERVER.asCore(name);
    auditor = SERVER.asAuditor(name);
  }

  /**
   * @param broken with the sale path of the module lab, which checks first and writes later
   */
  ConfigurableApplicationContext startCore(boolean broken) {
    return startCore(broken, PROVIDER, PROVIDER.url());
  }

  /** The other tests decide themselves when an expired hold ends. Here it happens as usual. */
  public ConfigurableApplicationContext openSale(boolean broken) {
    return startCore(broken, PROVIDER, PROVIDER.url(), "1s");
  }

  /**
   * @param providerUrl where the core thinks the provider is
   */
  ConfigurableApplicationContext startCore(boolean broken, PaymentSim provider, URI providerUrl) {
    return startCore(broken, provider, providerUrl, "1h");
  }

  private ConfigurableApplicationContext startCore(
      boolean broken, PaymentSim provider, URI providerUrl, String reaperInterval) {
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(CoreApplication.class)
            .run(
                "--spring.datasource.url=" + url,
                "--spring.datasource.password=" + SERVER.corePassword(),
                "--doublebook.token-secret=" + DatabaseServer.random(),
                "--server.port=0",
                "--doublebook.payments.provider-url=" + providerUrl,
                "--doublebook.payments.provider-key=" + provider.settings().merchantKey(),
                "--doublebook.payments.webhook-secret=" + provider.settings().webhookSecret(),
                "--doublebook.payments.poll-interval=50ms",
                "--doublebook.payments.longest-pause=500ms",
                "--doublebook.reaper-interval=" + reaperInterval,
                "--doublebook.sabotage=" + broken);
    String port = context.getEnvironment().getRequiredProperty("local.server.port");
    provider.sendNoticesTo(URI.create("http://localhost:" + port + "/api/v1/webhooks/payments"));
    return context;
  }

  void migrateCore() {
    Flyway.configure().dataSource(core).locations("classpath:db/migration").load().migrate();
  }

  JdbcClient asCore() {
    return JdbcClient.create(core);
  }

  /** A connection of somebody else. The database ends an idle transaction of the core itself. */
  Connection connect() throws SQLException {
    return DriverManager.getConnection(url, "core_app", SERVER.corePassword());
  }

  JdbcClient asAuditor() {
    return JdbcClient.create(auditor);
  }

  /** What a restart gives: the same database and nothing in memory. */
  Auditor auditor(Path drafts, Duration gapGrace) {
    return auditor("", drafts, gapGrace);
  }

  Auditor auditor(String wireLogServers, Path drafts, Duration gapGrace) {
    return auditor(
        new Auditor.Settings(wireLogServers, "", "", Duration.ofSeconds(60), drafts, gapGrace));
  }

  Auditor auditor(Auditor.Settings settings) {
    return DatabaseServer.auditor(auditor, settings);
  }

  private static PaymentSim startProvider() {
    try {
      return PaymentSim.temporary();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
