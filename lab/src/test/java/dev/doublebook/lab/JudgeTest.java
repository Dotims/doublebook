package dev.doublebook.lab;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.auditor.Auditor;
import dev.doublebook.auditor.Finding;
import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.CheckoutService;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The same race against the real core and the broken one. The judge must tell them apart. */
class JudgeTest {

  private static final int BUYERS = 32;

  /** The first race finds 1 open connection to the database, so its buyers may hardly meet. */
  private static final int RACES = 5;

  @TempDir Path drafts;

  @Test
  void realCoreSurvivesTheRaceAndTheAuditorFindsNothing() throws Exception {
    RealDatabase database = new RealDatabase();
    try (ConfigurableApplicationContext core = database.startCore(false)) {
      List<Integer> tickets = races(core);

      List<Finding> findings = database.auditor(drafts, Duration.ofSeconds(10)).runOnce();

      assertThat(tickets).containsOnly(1);
      assertThat(findings).isEmpty();
    }
  }

  @Test
  void brokenCoreSellsTheSeatTwiceAndTheAuditorCatchesIt() throws Exception {
    RealDatabase database = new RealDatabase();
    try (ConfigurableApplicationContext core = database.startCore(true)) {
      List<Integer> tickets = races(core);

      Auditor auditor = database.auditor(drafts, Duration.ofSeconds(10));
      List<Finding> findings = auditor.runOnce();

      assertThat(tickets).anyMatch(sold -> sold > 1);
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
    RealDatabase database = new RealDatabase();
    try (ConfigurableApplicationContext core = database.startCore(false)) {
      Auditor auditor = database.auditor(drafts, Duration.ofMillis(200));
      try (Connection open = database.connect()) {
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

  /** How many tickets each race sold for its seat. */
  private static List<Integer> races(ConfigurableApplicationContext core) throws Exception {
    List<Integer> tickets = new ArrayList<>();
    for (int race = 0; race < RACES; race++) {
      tickets.add(raceForSeatOne(core));
    }
    return tickets;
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
                checkouts.checkout(buyer, hold, "ok", key());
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

  private static String key() {
    return UUID.randomUUID().toString();
  }
}
