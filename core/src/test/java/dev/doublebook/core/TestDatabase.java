package dev.doublebook.core;

import java.nio.file.Path;
import java.util.UUID;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** One PostgreSQL per test JVM, with the same roles as the local stack and random credentials. */
public final class TestDatabase {

  private static final String CORE_PASSWORD = random();
  private static final String TOKEN_SECRET = random();
  private static final PostgreSQLContainer POSTGRES = start();

  private TestDatabase() {}

  public static String jdbcUrl() {
    return POSTGRES.getJdbcUrl();
  }

  public static String corePassword() {
    return CORE_PASSWORD;
  }

  public static String tokenSecret() {
    return TOKEN_SECRET;
  }

  private static PostgreSQLContainer start() {
    Path init = Path.of(System.getProperty("doublebook.rootDir"), "deploy/postgres/init.sql");
    PostgreSQLContainer container =
        new PostgreSQLContainer("postgres:19")
            .withDatabaseName("doublebook")
            .withEnv("CORE_DB_PASSWORD", CORE_PASSWORD)
            .withEnv("AUDITOR_DB_PASSWORD", random())
            .withCopyFileToContainer(
                MountableFile.forHostPath(init), "/docker-entrypoint-initdb.d/01-init.sql")
            .withCreateContainerCmdModifier(
                cmd -> cmd.getHostConfig().withMemory(512L * 1024 * 1024));
    container.start();
    return container;
  }

  private static String random() {
    return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
  }
}
