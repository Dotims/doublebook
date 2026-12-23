package dev.doublebook.auditor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** What the auditor can say about attempts that it has not read. */
class EdgeLogTest {

  private static final Instant T0 = Instant.parse("2026-12-23T17:00:00Z");
  private static final Duration GRACE = Duration.ofSeconds(10);

  private final EdgeLog log = new EdgeLog();

  @BeforeEach
  void openTheLog() {
    count(0, 0);
  }

  @Test
  void logIsCompleteUpToTheLastCountWhoseAttemptsWereAllRead() {
    attempt(2, 1);
    attempt(1, 1);
    count(2, 1);
    count(3, 2);

    assertThat(log.completeUntil()).isEqualTo(at(1));
    assertThat(log.missing()).isZero();
  }

  @Test
  void attemptThatComesWithinTheGracePeriodWasNeverMissing() {
    attempt(1, 1);
    attempt(3, 1);
    count(3, 1);
    log.settle(at(9), GRACE);
    assertThat(log.completeUntil()).isEqualTo(at(0));

    attempt(2, 9);

    assertThat(log.completeUntil()).isEqualTo(at(1));
    assertThat(log.missing()).isZero();
    assertThat(log.lossAt()).isNull();
  }

  @Test
  void attemptsThatNeverComeAreCountedAsMissing() {
    attempt(1, 1);
    attempt(3, 1);
    count(4, 1);
    attempt(5, 2);
    count(5, 2);

    log.settle(at(12), GRACE);

    assertThat(log.missing()).as("2 and 4").isEqualTo(2);
    assertThat(log.lossAt()).isEqualTo(at(1));
    assertThat(log.completeUntil()).as("nothing is missing between 4 and 5").isEqualTo(at(2));
  }

  @Test
  void everyCountThatIsOverdueIsSettledAtOnce() {
    count(1, 1);
    count(2, 2);

    log.settle(at(13), GRACE);

    assertThat(log.missing()).isEqualTo(2);
    assertThat(log.completeUntil()).isEqualTo(at(2));
  }

  @Test
  void attemptThatWasGivenUpStaysMissing() {
    count(2, 1);
    log.settle(at(12), GRACE);

    attempt(1, 13);

    assertThat(log.missing()).isEqualTo(2);
    assertThat(log.attempts()).isZero();
  }

  @Test
  void linesThatAreReadAgainChangeNothing() {
    attempt(1, 1);
    attempt(3, 1);
    attempt(3, 1);
    count(1, 1);
    log.settle(at(62), GRACE);
    assertThat(log.isLost()).isTrue();

    attempt(1, 63);
    attempt(3, 63);
    log.read(new WireEntry.Count("edge", 1, at(1), false), at(63));

    assertThat(log.isLost()).isTrue();
    assertThat(log.attempts()).isEqualTo(2);
    assertThat(log.missing()).isEqualTo(1);
  }

  @Test
  void lastCountClosesTheLogOnceEverythingBeforeItWasRead() {
    log.read(new WireEntry.Count("edge", 1, at(1), true), at(1));
    assertThat(log.isOpen()).isTrue();
    attempt(1, 2);
    assertThat(log.isOpen()).isFalse();

    log.settle(at(1000), GRACE);

    assertThat(log.isLost()).isFalse();
  }

  @Test
  void silentEdgeIsLostUntilItWritesAgain() {
    attempt(1, 1);
    attempt(4, 1);
    log.settle(at(61), GRACE);
    assertThat(log.isOpen()).isTrue();

    log.settle(at(62), GRACE);

    assertThat(log.isLost()).isTrue();
    assertThat(log.missing()).as("2 and 3, and nobody knows about 5").isEqualTo(2);
    assertThat(log.lossAt()).isEqualTo(at(62));

    count(4, 63);

    assertThat(log.isOpen()).isTrue();
    assertThat(log.completeUntil()).isEqualTo(at(63));
  }

  @Test
  void attemptsAreCountedByWhatTheVisitorWasTold() {
    log.read(new WireEntry.Attempt("edge", 1, false, 201, null), at(1));
    log.read(new WireEntry.Attempt("edge", 2, true, 201, null), at(1));
    log.read(new WireEntry.Attempt("edge", 3, true, 409, null), at(1));
    log.read(new WireEntry.Attempt("edge", 4, true, 500, null), at(1));
    log.read(new WireEntry.Attempt("edge", 5, true, 0, null), at(1));

    assertThat(log)
        .extracting(EdgeLog::attempts, EdgeLog::granted, EdgeLog::refused, EdgeLog::unanswered)
        .containsExactly(4L, 1L, 1L, 2L);
  }

  @Test
  void nothingIsForgottenWhenItIsStoredAndLoaded() {
    JsonMapper json = JsonMapper.builder().build();
    attempt(1, 1);
    attempt(3, 1);
    count(4, 1);

    EdgeLog loaded = json.readValue(json.writeValueAsString(log), EdgeLog.class);
    loaded.settle(at(12), GRACE);

    assertThat(loaded.missing()).isEqualTo(2);
    assertThat(loaded.attempts()).isEqualTo(2);
    assertThat(loaded.completeUntil()).isEqualTo(at(1));
  }

  private void attempt(long seq, long second) {
    log.read(new WireEntry.Attempt("edge", seq, true, 409, null), at(second));
  }

  private void count(long count, long second) {
    log.read(new WireEntry.Count("edge", count, at(second), false), at(second));
  }

  private static Instant at(long second) {
    return T0.plusSeconds(second);
  }
}
