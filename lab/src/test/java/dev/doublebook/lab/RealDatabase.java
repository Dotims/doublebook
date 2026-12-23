package dev.doublebook.lab;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.core.CoreApplication;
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
final class RealDatabase {

  private static final String CORE_PASSWORD = random();
  private static final String AUDITOR_PASSWORD = random();
  private static final AtomicInteger COUNT = new AtomicInteger();
  private static final PostgreSQLContainer POSTGRES = start();
  private static final DataSource ADMIN =
      source(url("postgres"), POSTGRES.getUsername(), POSTGRES.getPassword());

  private final String url;
  private final DataSource core;
  private final DataSource auditor;

  RealDatabase() {
    String name = "test_" + COUNT.incrementAndGet();
    JdbcClient.create(ADMIN).sql("CREATE DATABASE " + name + " TEMPLATE doublebook").update();
    url = url(name);
    core = source(url, "core_app", CORE_PASSWORD);
    auditor = source(url, "auditor", AUDITOR_PASSWORD);
  }

  /**
   * @param broken with the seat claims of the module lab, which check first and write later
   */
  ConfigurableApplicationContext startCore(boolean broken) {
    return new SpringApplicationBuilder(CoreApplication.class)
        .run(
            "--spring.datasource.url=" + url,
            "--spring.datasource.password=" + CORE_PASSWORD,
            "--doublebook.token-secret=" + random(),
            "--server.port=0",
            "--doublebook.reaper-interval=1h",
            "--doublebook.sabotage=" + broken);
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
    Flyway.configure()
        .dataSource(auditor)
        .schemas("audit")
        .defaultSchema("audit")
        .locations("classpath:db/audit")
        .load()
        .migrate();
    return new Auditor(auditor, wireLogServers, drafts, gapGrace);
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
