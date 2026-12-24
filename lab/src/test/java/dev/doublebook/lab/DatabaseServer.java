package dev.doublebook.lab;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.ExposedPort;
import dev.doublebook.auditor.Auditor;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** A PostgreSQL server, set up by the init script and with the roles of the real one. */
final class DatabaseServer implements AutoCloseable {

  private final String corePassword = random();
  private final String auditorPassword = random();
  private final PostgreSQLContainer container;

  DatabaseServer() {
    Path init = Path.of(System.getProperty("doublebook.rootDir"), "deploy/postgres/init.sql");
    container =
        new PostgreSQLContainer("postgres:19")
            .withDatabaseName("doublebook")
            .withEnv("CORE_DB_PASSWORD", corePassword)
            .withEnv("AUDITOR_DB_PASSWORD", auditorPassword)
            .withCopyFileToContainer(
                MountableFile.forHostPath(init), "/docker-entrypoint-initdb.d/01-init.sql")
            .withCreateContainerCmdModifier(
                cmd -> cmd.getHostConfig().withMemory(512L * 1024 * 1024));
    container.start();
  }

  void createDatabase(String name) {
    try (SingleConnectionDataSource admin =
        source(url(port(), "postgres"), container.getUsername(), container.getPassword())) {
      JdbcClient.create(admin).sql("CREATE DATABASE " + name + " TEMPLATE doublebook").update();
    }
  }

  /** Docker gives the server another port whenever it starts. */
  int port() {
    return Integer.parseInt(
        container
            .getCurrentContainerInfo()
            .getNetworkSettings()
            .getPorts()
            .getBindings()
            .get(ExposedPort.tcp(PostgreSQLContainer.POSTGRESQL_PORT))[0]
            .getHostPortSpec());
  }

  static String url(int port, String database) {
    return "jdbc:postgresql://localhost:" + port + "/" + database;
  }

  String corePassword() {
    return corePassword;
  }

  String auditorPassword() {
    return auditorPassword;
  }

  SingleConnectionDataSource asCore(String database) {
    return source(url(port(), database), "core_app", corePassword);
  }

  SingleConnectionDataSource asAuditor(String database) {
    return source(url(port(), database), "auditor", auditorPassword);
  }

  /** What a restart gives: the same database and nothing in memory. */
  static Auditor auditor(DataSource database, Auditor.Settings settings) {
    Flyway.configure()
        .dataSource(database)
        .schemas("audit")
        .defaultSchema("audit")
        .locations("classpath:db/audit")
        .load()
        .migrate();
    return new Auditor(database, settings);
  }

  /**
   * Stops everything that reads or writes the changes of seats, waits until the auditor is stuck
   * there as well, and lets the fault happen at that moment. The core and its relay never rest for
   * that long, so all three are in the middle of a statement.
   */
  void whileStatementsAreInTheAir(String database, Runnable fault) {
    try (SingleConnectionDataSource admin =
        source(url(port(), database), container.getUsername(), container.getPassword())) {
      JdbcClient sql = JdbcClient.create(admin);
      new TransactionTemplate(new DataSourceTransactionManager(admin))
          .executeWithoutResult(status -> {
            sql.sql("LOCK TABLE domain_event IN ACCESS EXCLUSIVE MODE").update();
            Instant giveUp = Instant.now().plusSeconds(20);
            while (sql.sql(
                        """
                        SELECT count(DISTINCT usename) FROM pg_stat_activity
                         WHERE wait_event_type = 'Lock' AND usename IN ('core_app', 'auditor')
                        """)
                    .query(Integer.class)
                    .single()
                < 2) {
              if (Instant.now().isAfter(giveUp)) {
                throw new IllegalStateException("Not everybody waits for the database");
              }
              LockSupport.parkNanos(Duration.ofMillis(50).toNanos());
            }
            fault.run();
          });
    }
  }

  /** As in a crash: no connection is closed properly and no transaction gets to its end. */
  void kill() {
    docker().killContainerCmd(container.getContainerId()).exec();
  }

  void restart() {
    docker().startContainerCmd(container.getContainerId()).exec();
  }

  private DockerClient docker() {
    return container.getDockerClient();
  }

  static String random() {
    return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
  }

  /** One connection for everything, because opening one takes longer than most statements. */
  private static SingleConnectionDataSource source(String url, String user, String password) {
    return new SingleConnectionDataSource(url, user, password, true);
  }

  @Override
  public void close() {
    container.stop();
  }
}
