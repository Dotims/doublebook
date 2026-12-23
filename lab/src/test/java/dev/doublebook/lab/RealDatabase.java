package dev.doublebook.lab;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.core.CoreApplication;
import dev.doublebook.payments.PaymentSim;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * A database of its own for each test, set up by the init script and with the roles of the real
 * one.
 */
public final class RealDatabase {

  private static final String CORE_PASSWORD = random();
  private static final String AUDITOR_PASSWORD = random();
  private static final AtomicInteger COUNT = new AtomicInteger();
  private static final PostgreSQLContainer POSTGRES = start();
  private static final PaymentSim PROVIDER = startProvider();
  private static final DataSource ADMIN =
      source(url("postgres"), POSTGRES.getUsername(), POSTGRES.getPassword());

  private final String url;
  private final DataSource core;
  private final DataSource auditor;

  public RealDatabase() {
    String name = "test_" + COUNT.incrementAndGet();
    JdbcClient.create(ADMIN).sql("CREATE DATABASE " + name + " TEMPLATE doublebook").update();
    url = url(name);
    core = source(url, "core_app", CORE_PASSWORD);
    auditor = source(url, "auditor", AUDITOR_PASSWORD);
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
                "--spring.datasource.password=" + CORE_PASSWORD,
                "--doublebook.token-secret=" + random(),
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
    Flyway.configure()
        .dataSource(auditor)
        .schemas("audit")
        .defaultSchema("audit")
        .locations("classpath:db/audit")
        .load()
        .migrate();
    return new Auditor(auditor, settings);
  }

  static String random() {
    return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
  }

  /** One connection for everything, because opening one takes longer than most statements. */
  private static DataSource source(String url, String user, String password) {
    return new SingleConnectionDataSource(url, user, password, true);
  }

  private static String url(String database) {
    return "jdbc:postgresql://"
        + POSTGRES.getHost()
        + ":"
        + POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
        + "/"
        + database;
  }

  private static PaymentSim startProvider() {
    try {
      return PaymentSim.temporary();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static PostgreSQLContainer start() {
    Path init = Path.of(System.getProperty("doublebook.rootDir"), "deploy/postgres/init.sql");
    PostgreSQLContainer container =
        new PostgreSQLContainer("postgres:19")
            .withDatabaseName("doublebook")
            .withEnv("CORE_DB_PASSWORD", CORE_PASSWORD)
            .withEnv("AUDITOR_DB_PASSWORD", AUDITOR_PASSWORD)
            .withCopyFileToContainer(
                MountableFile.forHostPath(init), "/docker-entrypoint-initdb.d/01-init.sql")
            .withCreateContainerCmdModifier(
                cmd -> cmd.getHostConfig().withMemory(512L * 1024 * 1024));
    container.start();
    return container;
  }
}
