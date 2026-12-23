package dev.doublebook.lab;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.Finding;
import dev.doublebook.core.CoreApplication;
import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.sale.CheckoutService;
import dev.doublebook.core.sale.HoldService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** The same race against the real core and the broken one. The judge must tell them apart. */
class JudgeTest {

  private static final int BUYERS = 32;
  private static final String CORE_PASSWORD = random();
  private static final String AUDITOR_PASSWORD = random();

  @TempDir Path drafts;

  @Test
  void realCoreSurvivesTheRaceAndTheAuditorFindsNothing() throws Exception {
    try (PostgreSQLContainer postgres = postgres();
        ConfigurableApplicationContext core = core(postgres, false)) {
      int tickets = raceForSeatOne(core);

      List<Finding> findings = auditor(postgres).runOnce();

      assertThat(tickets).isEqualTo(1);
      assertThat(findings).isEmpty();
    }
  }

  @Test
  void brokenCoreSellsTheSeatTwiceAndTheAuditorCatchesIt() throws Exception {
    try (PostgreSQLContainer postgres = postgres();
        ConfigurableApplicationContext core = core(postgres, true)) {
      int tickets = raceForSeatOne(core);

      Auditor auditor = auditor(postgres);
      List<Finding> findings = auditor.runOnce();

      assertThat(tickets).isGreaterThan(1);
      assertThat(findings)
          .extracting(Finding::checkId)
          .contains("state/two-valid-tickets", "state/backstop-missing")
          .anyMatch(check -> check.startsWith("history/"));
      assertThat(findings).extracting(Finding::invariant).contains("I1", "I2");
      assertThat(auditor.violations())
          .allSatisfy(v -> assertThat(v.evidence()).isNotBlank())
          .anySatisfy(v -> assertThat(v.evidence()).contains("\"tickets\""));
      try (Stream<Path> files = Files.list(drafts)) {
        assertThat(files).anyMatch(p -> p.getFileName().toString().contains("-I1"));
      }
      assertThat(auditor.runOnce()).as("a violation is reported once").isEmpty();
    }
  }

  @Test
  void auditorIsBlindWhileAnOpenTransactionHidesNewEvents() throws Exception {
    try (PostgreSQLContainer postgres = postgres();
        ConfigurableApplicationContext core = core(postgres, false)) {
      Auditor auditor = auditor(postgres, Duration.ofMillis(200));
      try (Connection open = core.getBean(DataSource.class).getConnection()) {
        open.setAutoCommit(false);
        try (Statement statement = open.createStatement()) {
          statement.execute("SELECT pg_current_xact_id()");
        }
        raceForSeatOne(core);

        auditor.runOnce();
        Thread.sleep(300);
        auditor.runOnce();

        assertThat(auditor.status().eventsChecked()).isZero();
        assertThat(auditor.status().blind()).isTrue();

        open.commit();
      }

      assertThat(auditor.runOnce()).isEmpty();
      assertThat(auditor.status().eventsChecked()).isPositive();
      assertThat(auditor.status().blind()).isFalse();
    }
  }

  /** Every buyer tries to hold seat 1 at the same moment, then every winner checks out. */
  private static int raceForSeatOne(ConfigurableApplicationContext core) throws Exception {
    Catalog catalog = core.getBean(Catalog.class);
    HoldService holds = core.getBean(HoldService.class);
    CheckoutService checkouts = core.getBean(CheckoutService.class);
    JdbcClient jdbc = core.getBean(JdbcClient.class);
    long event = catalog.createEvent("judge", Catalog.Layout.single(4), 60, 5000);

    CountDownLatch start = new CountDownLatch(1);
    List<Future<Boolean>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < BUYERS; i++) {
        UUID buyer =
            jdbc.sql("INSERT INTO buyer (id, pseudonym) VALUES (uuidv7(), 'judge') RETURNING id")
                .query(UUID.class)
                .single();
        results.add(
            pool.submit(() -> {
              start.await();
              try {
                UUID hold = holds.create(buyer, event, List.of(1), key()).body().holdId();
                checkouts.checkout(buyer, hold, key());
                return true;
              } catch (ApiException e) {
                return false;
              }
            }));
      }
      start.countDown();
      for (Future<Boolean> result : results) {
        result.get();
      }
    }
    return jdbc.sql(
            "SELECT count(*) FROM ticket WHERE event_id = :e AND seat_no = 1 AND status = 'VALID'")
        .param("e", event)
        .query(Integer.class)
        .single();
  }

  private Auditor auditor(PostgreSQLContainer postgres) {
    return auditor(postgres, Duration.ofSeconds(10));
  }

  private Auditor auditor(PostgreSQLContainer postgres, Duration gapGrace) {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    dataSource.setUrl(postgres.getJdbcUrl());
    dataSource.setUser("auditor");
    dataSource.setPassword(AUDITOR_PASSWORD);
    Flyway.configure()
        .dataSource(dataSource)
        .schemas("audit")
        .defaultSchema("audit")
        .locations("classpath:db/audit")
        .load()
        .migrate();
    return new Auditor(JdbcClient.create(dataSource), drafts, gapGrace);
  }

  private static ConfigurableApplicationContext core(PostgreSQLContainer postgres, boolean broken) {
    return new SpringApplicationBuilder(CoreApplication.class)
        .run(
            "--spring.datasource.url=" + postgres.getJdbcUrl(),
            "--spring.datasource.password=" + CORE_PASSWORD,
            "--doublebook.token-secret=" + random(),
            "--server.port=0",
            "--doublebook.reaper-interval=1h",
            "--doublebook.sabotage=" + broken);
  }

  private static PostgreSQLContainer postgres() {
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

  private static String key() {
    return UUID.randomUUID().toString();
  }

  private static String random() {
    return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
  }
}
