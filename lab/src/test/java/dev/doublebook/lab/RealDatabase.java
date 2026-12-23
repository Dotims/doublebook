package dev.doublebook.lab;

import dev.doublebook.auditor.Auditor;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * A database of its own for each test, set up by the init script and with the roles of the real
 * one.
 */
final class RealDatabase {

  static final String CORE_PASSWORD = random();

  private static final String AUDITOR_PASSWORD = random();
  private static final AtomicInteger COUNT = new AtomicInteger();
  private static final PostgreSQLContainer POSTGRES = start();

  final String url;

  RealDatabase() {
    String name = "test_" + COUNT.incrementAndGet();
    JdbcClient.create(source(url("postgres"), POSTGRES.getUsername(), POSTGRES.getPassword()))
        .sql("CREATE DATABASE " + name + " TEMPLATE doublebook")
        .update();
    url = url(name);
  }

  void migrateCore() {
    Flyway.configure()
        .dataSource(source(url, "core_app", CORE_PASSWORD))
        .locations("classpath:db/migration")
        .load()
        .migrate();
  }

  JdbcClient asCore() {
    return JdbcClient.create(source(url, "core_app", CORE_PASSWORD));
  }

  /** What a restart gives: the same database and nothing in memory. */
  Auditor auditor(Path drafts, Duration gapGrace) {
    DataSource source = source(url, "auditor", AUDITOR_PASSWORD);
    Flyway.configure()
        .dataSource(source)
        .schemas("audit")
        .defaultSchema("audit")
        .locations("classpath:db/audit")
        .load()
        .migrate();
    return new Auditor(JdbcClient.create(source), drafts, gapGrace);
  }

  static String random() {
    return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
  }

  private static DataSource source(String url, String user, String password) {
    PGSimpleDataSource source = new PGSimpleDataSource();
    source.setUrl(url);
    source.setUser(user);
    source.setPassword(password);
    return source;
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
