package dev.doublebook.auditor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HistoryAuditTest {

  private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
  private static final Duration GRACE = Duration.ofSeconds(10);
  private static final OffsetDateTime T0 =
      OffsetDateTime.of(2026, 12, 23, 12, 0, 0, 0, ZoneOffset.UTC);

  private final HistoryAudit audit = new HistoryAudit(GRACE);
  private final UUID hold = UUID.randomUUID();
  private long id;

  @Test
  void eventsThatArriveOutOfOrderAreAppliedInVersionOrder() {
    assertThat(audit.accept(List.of(sold(1, 2)), NOW)).isEmpty();
    assertThat(audit.applied()).isZero();

    assertThat(audit.accept(List.of(held(1, 1)), NOW)).isEmpty();
    assertThat(audit.applied()).isEqualTo(2);
  }

  @Test
  void versionThatWasAlreadyAppliedBreaksI12() {
    audit.accept(List.of(held(1, 1)), NOW);

    assertThat(audit.accept(List.of(held(1, 1)), NOW))
        .extracting(Finding::checkId)
        .containsExactly("history/version-reused");
  }

  @Test
  void versionThatIsAlreadyWaitingBreaksI12() {
    audit.accept(List.of(sold(1, 2)), NOW);

    assertThat(audit.accept(List.of(sold(1, 2)), NOW))
        .extracting(Finding::checkId)
        .containsExactly("history/version-reused");
  }

  @Test
  void seatsDoNotShareVersions() {
    assertThat(audit.accept(List.of(held(1, 1), held(2, 1)), NOW)).isEmpty();
    assertThat(audit.seatsTracked()).isEqualTo(2);
  }

  @Test
  void illegalStepIsReportedWhenItsTurnComes() {
    assertThat(audit.accept(List.of(sold(1, 1)), NOW))
        .extracting(Finding::checkId)
        .containsExactly("history/sold-to-non-owner");
  }

  @Test
  void gapOlderThanTheGracePeriodBreaksI12() {
    audit.accept(List.of(sold(1, 2)), NOW);

    assertThat(audit.gaps(NOW)).isEmpty();
    assertThat(audit.gaps(NOW.plus(GRACE))).isEmpty();
    assertThat(audit.gaps(NOW.plus(GRACE).plusMillis(1)))
        .extracting(Finding::checkId)
        .containsExactly("history/missing-event");
  }

  @Test
  void gapThatClosesInTimeIsForgotten() {
    audit.accept(List.of(sold(1, 2)), NOW);
    audit.gaps(NOW);
    audit.accept(List.of(held(1, 1)), NOW.plusSeconds(1));

    assertThat(audit.gaps(NOW.plus(GRACE).plusSeconds(5))).isEmpty();
  }

  @Test
  void laterGapOnTheSameSeatGetsItsOwnGracePeriod() {
    audit.accept(List.of(sold(1, 2)), NOW);
    audit.gaps(NOW);
    audit.accept(List.of(held(1, 1)), NOW.plusSeconds(1));
    Instant secondGap = NOW.plusSeconds(11);
    audit.accept(List.of(held(1, 4)), secondGap);

    assertThat(audit.gaps(secondGap)).isEmpty();
    assertThat(audit.gaps(secondGap.plus(GRACE).plusMillis(1)))
        .extracting(Finding::checkId)
        .containsExactly("history/missing-event");
  }

  private SeatEvent held(int seatNo, long version) {
    return event("SEAT_HELD", seatNo, version, null);
  }

  private SeatEvent sold(int seatNo, long version) {
    return event("SEAT_SOLD", seatNo, version, UUID.randomUUID());
  }

  private SeatEvent event(String type, int seatNo, long version, UUID ticket) {
    id++;
    return new SeatEvent(
        id,
        type,
        1,
        seatNo,
        version,
        hold,
        ticket,
        hold,
        T0.plusSeconds(version),
        T0.plusSeconds(120));
  }
}
