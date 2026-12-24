package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.RandomBuyers.Outcome;
import dev.doublebook.attacker.RandomBuyers.Rules;
import dev.doublebook.lab.FragileSale;
import dev.doublebook.lab.FragileSale.Fault;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.util.FileSystemUtils;

/**
 * Something breaks for 2.5 seconds while 16 buyers fight over 12 seats. The sale has to work again
 * by itself, every buyer has to get an answer in the end, all answers have to make sense together,
 * and the auditor has to agree.
 */
@Tag("faults")
@Timeout(400)
class FaultTest {

  /** The logs of the services, the auditor's drafts and one line for each fault. */
  private static final Path NOTES =
      Path.of(System.getProperty("doublebook.rootDir"), "lab/build/faults");

  private static final List<String> REPORT_LINES = new ArrayList<>();
  private static FragileSale sale;

  @BeforeAll
  static void open() throws Exception {
    FileSystemUtils.deleteRecursively(NOTES);
    sale = new FragileSale(Files.createDirectories(NOTES));
  }

  @AfterAll
  static void close() throws Exception {
    Files.write(NOTES.resolve("report.txt"), REPORT_LINES);
    sale.close();
  }

  @ParameterizedTest
  @EnumSource(Fault.class)
  void nobodyIsToldAnythingThatCannotBeTrue(Fault fault) throws Exception {
    Api api = new Api(sale.url());
    Api auditor = new Api(sale.auditorUrl());
    Rules rules =
        new Rules(
            12,
            Duration.ofSeconds(2),
            Duration.ofSeconds(3),
            Duration.ofSeconds(120),
            fault.clockMoves());
    long event = api.arena(rules.seats(), 2);
    RandomBuyers buyers = new RandomBuyers(api, event, rules);
    Verdict.Before before = Verdict.Before.read(auditor);

    Outcome outcome = whileBuyersAreBusy(buyers, fault);

    REPORT_LINES.add(
        "%-26s %4d holds, %3d paid, %5d answers fit together, %4d requests failed, longest wait %.1f s"
            .formatted(
                fault.name().toLowerCase(Locale.ROOT).replace('_', ' '),
                outcome.holds(),
                outcome.paid(),
                outcome.answers(),
                api.failures(),
                outcome.longestWait().toMillis() / 1000.0));
    assertThat(outcome.contradictions()).isEmpty();
    assertThat(outcome.surprises()).isEmpty();
    assertThat(outcome.undecided()).isSubsetOf(honestAnswersDuring(fault));
    assertThat(sale.openPurchases()).isZero();
    assertThat(sale.missingOnTheMap(event)).isEmpty();
    assertThat(sale.violations()).isEmpty();

    Verdict verdict = Verdict.await(auditor, before, Duration.ofSeconds(60));
    assertThat(verdict.obstacle()).as("why the running auditor has no verdict").isNull();
    assertThat(verdict.newViolations()).isZero();
    assertThat(verdict.eventsChecked()).isPositive();
  }

  private static Outcome whileBuyersAreBusy(RandomBuyers buyers, Fault fault) throws Exception {
    AtomicBoolean open = new AtomicBoolean(true);
    long seed = new Random().nextLong();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      Future<Outcome> told = pool.submit(() -> buyers.run(16, open::get, seed));
      try {
        awaitMoreHolds(buyers);
        sale.happens(fault);
        Thread.sleep(2500);
        sale.isOver(fault);
        awaitMoreHolds(buyers);
      } finally {
        open.set(false);
      }
      return told.get();
    }
  }

  private static void awaitMoreHolds(RandomBuyers buyers) throws InterruptedException {
    int enough = buyers.holds() + 20;
    Instant giveUp = Instant.now().plusSeconds(60);
    while (buyers.holds() < enough) {
      assertThat(Instant.now()).as("nobody gets a seat any more").isBefore(giveUp);
      Thread.sleep(50);
    }
  }

  /** What a request may be told that has to be repeated. Anything else is an error of the core. */
  private static List<String> honestAnswersDuring(Fault fault) {
    if (fault == Fault.CORE_KILLED) {
      return List.of("0 IO_ERROR");
    }
    return fault.isAboutTheDatabase() ? List.of("503 UNAVAILABLE") : List.of();
  }
}
