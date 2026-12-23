package dev.doublebook.auditor;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** The auditor's own idea of a seat. It is written without looking at the core's code. */
public final class SeatModel {

  public sealed interface State {
    record Free() implements State {}

    record Held(
        UUID hold, UUID buyer, OffsetDateTime since, OffsetDateTime deadline, boolean extended)
        implements State {
      boolean isOverAt(OffsetDateTime time) {
        return deadline == null || !time.isBefore(deadline);
      }

      Held until(OffsetDateTime later) {
        return new Held(hold, buyer, since, later, true);
      }
    }

    record Sold(UUID ticket, UUID buyer) implements State {}
  }

  private State state = new State.Free();

  /** Buyers whose hold for this seat has expired, and until when others go first. */
  private final Map<UUID, OffsetDateTime> cooling = new HashMap<>();

  public State state() {
    return state;
  }

  /** Follows the event even when it is illegal, so one violation does not hide the next. */
  public Optional<Finding> apply(SeatEvent event) {
    Optional<Finding> finding =
        switch (event.type()) {
          case "SEAT_HELD" -> held(event);
          case "SEAT_EXTENDED" -> extended(event);
          case "SEAT_FREED" -> freed(event);
          case "SEAT_SOLD" -> sold(event);
          default ->
              Optional.of(
                  Finding.brokenBy(
                      event, "I12", "history/unknown-event", "Unknown event " + event.type()));
        };
    if (event.type().equals("SEAT_HELD") || event.type().equals("SEAT_FREED")) {
      noteExpiry(event);
    }
    state =
        switch (event.type()) {
          case "SEAT_HELD" ->
              new State.Held(
                  event.holdId(), event.buyerId(), event.occurredAt(), event.deadline(), false);
          case "SEAT_EXTENDED" ->
              state instanceof State.Held held ? held.until(event.deadline()) : state;
          case "SEAT_SOLD" -> new State.Sold(event.ticketId(), event.buyerId());
          case "SEAT_FREED" -> new State.Free();
          default -> state;
        };
    return finding;
  }

  /** A hold has expired if it had not ended by its deadline, whatever ended it afterwards. */
  private void noteExpiry(SeatEvent event) {
    cooling.values().removeIf(until -> !until.isAfter(event.occurredAt()));
    if (state instanceof State.Held held
        && held.deadline() != null
        && held.isOverAt(event.occurredAt())
        && event.coolDown() != null) {
      cooling.put(held.buyer(), held.deadline().plus(event.coolDown()));
    }
  }

  private Optional<Finding> held(SeatEvent event) {
    return switch (state) {
      case State.Free free -> newHold(event);
      case State.Held held when held.isOverAt(event.occurredAt()) -> newHold(event);
      case State.Held held ->
          Optional.of(
              Finding.brokenBy(
                  event,
                  "I2",
                  "history/held-while-held",
                  "Seat was given to hold "
                      + event.holdId()
                      + " while hold "
                      + held.hold()
                      + " was live until "
                      + held.deadline()));
      case State.Sold sold ->
          Optional.of(
              Finding.brokenBy(
                  event,
                  "I1",
                  "history/held-while-sold",
                  "Seat was given to hold "
                      + event.holdId()
                      + " although ticket "
                      + sold.ticket()
                      + " is valid"));
    };
  }

  private Optional<Finding> newHold(SeatEvent event) {
    OffsetDateTime coolUntil = cooling.get(event.buyerId());
    if (coolUntil != null && coolUntil.isAfter(event.occurredAt())) {
      return Optional.of(
          Finding.brokenBy(
              event,
              "I6",
              "history/held-again-too-soon",
              "Hold "
                  + event.holdId()
                  + " began although the same buyer had to stay away until "
                  + coolUntil));
    }
    return withDeadline(event, event.occurredAt());
  }

  private static Optional<Finding> withDeadline(SeatEvent event, OffsetDateTime since) {
    if (event.deadline() == null) {
      return Optional.of(
          Finding.brokenBy(
              event,
              "I6",
              "history/no-deadline",
              "Seat was given to hold " + event.holdId() + " without a deadline"));
    }
    if (event.maxLife() != null && event.deadline().isAfter(since.plus(event.maxLife()))) {
      return Optional.of(
          Finding.brokenBy(
              event,
              "I6",
              "history/deadline-beyond-max",
              "Hold "
                  + event.holdId()
                  + " began at "
                  + since
                  + " and may last until "
                  + event.deadline()));
    }
    return Optional.empty();
  }

  private Optional<Finding> extended(SeatEvent event) {
    if (!(state instanceof State.Held held) || !Objects.equals(held.hold(), event.holdId())) {
      return Optional.of(
          Finding.brokenBy(
              event,
              "I2",
              "history/extended-by-non-owner",
              "Seat was kept for hold " + event.holdId() + " which did not own it"));
    }
    if (held.extended()) {
      return Optional.of(
          Finding.brokenBy(
              event,
              "I6",
              "history/extended-twice",
              "Hold " + event.holdId() + " got more time for the second time"));
    }
    return withDeadline(event, held.since());
  }

  private Optional<Finding> freed(SeatEvent event) {
    if (state instanceof State.Held held && Objects.equals(held.hold(), event.holdId())) {
      return Optional.empty();
    }
    return Optional.of(
        Finding.brokenBy(
            event,
            "I2",
            "history/freed-by-non-owner",
            "Seat was freed for hold " + event.holdId() + " which did not own it"));
  }

  private Optional<Finding> sold(SeatEvent event) {
    return switch (state) {
      case State.Held held when Objects.equals(held.hold(), event.holdId()) ->
          Objects.equals(held.buyer(), event.buyerId())
              ? Optional.empty()
              : Optional.of(
                  Finding.brokenBy(
                      event,
                      "I8",
                      "history/sold-to-other-buyer",
                      "Ticket " + event.ticketId() + " went to a buyer who did not hold the seat"));
      case State.Sold sold ->
          Optional.of(
              Finding.brokenBy(
                  event,
                  "I1",
                  "history/sold-twice",
                  "Ticket "
                      + event.ticketId()
                      + " was issued although ticket "
                      + sold.ticket()
                      + " is valid"));
      default ->
          Optional.of(
              Finding.brokenBy(
                  event,
                  "I2",
                  "history/sold-to-non-owner",
                  "Ticket "
                      + event.ticketId()
                      + " was issued to a hold that did not own the seat"));
    };
  }
}
