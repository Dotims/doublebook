package dev.doublebook.auditor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SeatModelTest {

  private static final OffsetDateTime T0 =
      OffsetDateTime.of(2026, 12, 23, 12, 0, 0, 0, ZoneOffset.UTC);
  private static final OffsetDateTime DEADLINE = T0.plusSeconds(120);
  private static final UUID BUYER = UUID.randomUUID();

  private final SeatModel seat = new SeatModel();
  private final UUID first = UUID.randomUUID();
  private final UUID second = UUID.randomUUID();
  private long version;

  @Test
  void seatIsHeldThenSoldToTheSameHold() {
    assertThat(seat.apply(held(first, T0))).isEmpty();
    assertThat(seat.apply(sold(first, T0.plusSeconds(30)))).isEmpty();

    assertThat(seat.state()).isInstanceOf(SeatModel.State.Sold.class);
  }

  @Test
  void holdIsFreedByItsOwnerAndTheSeatCanBeHeldAgain() {
    seat.apply(held(first, T0));

    assertThat(seat.apply(freed(first, T0.plusSeconds(5)))).isEmpty();
    assertThat(seat.apply(held(second, T0.plusSeconds(6)))).isEmpty();
  }

  @Test
  void takeoverAtTheDeadlineIsLegal() {
    seat.apply(held(first, T0));

    assertThat(seat.apply(held(second, DEADLINE))).isEmpty();
  }

  @Test
  void takeoverBeforeTheDeadlineBreaksI2() {
    seat.apply(held(first, T0));

    assertBroken(
        seat.apply(held(second, DEADLINE.minusNanos(1000))), "I2", "history/held-while-held");
  }

  @Test
  void holdOnASoldSeatBreaksI1() {
    seat.apply(held(first, T0));
    seat.apply(sold(first, T0.plusSeconds(1)));

    assertBroken(
        seat.apply(held(second, DEADLINE.plusSeconds(1))), "I1", "history/held-while-sold");
  }

  @Test
  void secondTicketForTheSeatBreaksI1() {
    seat.apply(held(first, T0));
    seat.apply(sold(first, T0.plusSeconds(1)));

    assertBroken(seat.apply(sold(first, T0.plusSeconds(2))), "I1", "history/sold-twice");
  }

  @Test
  void ticketForAFreeSeatBreaksI2() {
    assertBroken(seat.apply(sold(first, T0)), "I2", "history/sold-to-non-owner");
  }

  @Test
  void ticketForAnotherHoldThanTheOwnerBreaksI2() {
    seat.apply(held(first, T0));

    assertBroken(seat.apply(sold(second, T0.plusSeconds(1))), "I2", "history/sold-to-non-owner");
  }

  @Test
  void ticketForAnotherBuyerThanTheOneWhoHeldTheSeatBreaksI8() {
    seat.apply(held(first, T0));
    SeatEvent toSomeoneElse =
        new SeatEvent(
            2,
            "SEAT_SOLD",
            1,
            7,
            2,
            first,
            UUID.randomUUID(),
            UUID.randomUUID(),
            T0.plusSeconds(1),
            null);

    assertBroken(seat.apply(toSomeoneElse), "I8", "history/sold-to-other-buyer");
  }

  @Test
  void holdWithoutADeadlineBreaksI6AndDoesNotStopTheAudit() {
    assertBroken(
        seat.apply(event("SEAT_HELD", first, null, T0, null)), "I6", "history/no-deadline");

    assertThat(seat.apply(held(second, T0.plusSeconds(1)))).isEmpty();
  }

  @Test
  void freeingForAHoldThatDoesNotOwnTheSeatBreaksI2() {
    seat.apply(held(first, T0));

    assertBroken(seat.apply(freed(second, T0.plusSeconds(1))), "I2", "history/freed-by-non-owner");
  }

  @Test
  void unknownEventBreaksI12AndLeavesTheSeatAsItWas() {
    seat.apply(held(first, T0));
    SeatModel.State before = seat.state();

    assertBroken(
        seat.apply(event("SEAT_PAINTED", first, null, T0.plusSeconds(1), null)),
        "I12",
        "history/unknown-event");
    assertThat(seat.state()).isEqualTo(before);
  }

  @Test
  void modelFollowsAnIllegalEventSoTheNextOneIsJudgedAgainstIt() {
    seat.apply(held(first, T0));
    seat.apply(held(second, T0.plusSeconds(1)));

    assertThat(seat.apply(sold(second, T0.plusSeconds(2)))).isEmpty();
  }

  private static void assertBroken(Optional<Finding> finding, String invariant, String checkId) {
    assertThat(finding).isPresent();
    assertThat(finding.orElseThrow().invariant()).isEqualTo(invariant);
    assertThat(finding.orElseThrow().checkId()).isEqualTo(checkId);
  }

  private SeatEvent held(UUID hold, OffsetDateTime at) {
    return event("SEAT_HELD", hold, null, at, at.plusSeconds(120));
  }

  private SeatEvent freed(UUID hold, OffsetDateTime at) {
    return event("SEAT_FREED", hold, null, at, null);
  }

  private SeatEvent sold(UUID hold, OffsetDateTime at) {
    return event("SEAT_SOLD", hold, UUID.randomUUID(), at, null);
  }

  private SeatEvent event(
      String type, UUID hold, UUID ticket, OffsetDateTime at, OffsetDateTime deadline) {
    version++;
    return new SeatEvent(version, type, 1, 7, version, hold, ticket, BUYER, at, deadline);
  }
}
