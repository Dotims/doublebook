package dev.doublebook.auditor;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** The auditor's own idea of a seat. It is written without looking at the core's code. */
public final class SeatModel {

  public sealed interface State {
    record Free() implements State {}

    record Held(UUID hold, UUID buyer, OffsetDateTime deadline) implements State {
      boolean isOverAt(OffsetDateTime time) {
        return deadline == null || !time.isBefore(deadline);
      }
    }

    record Sold(UUID ticket, UUID buyer) implements State {}
  }

  private State state = new State.Free();

  public State state() {
    return state;
  }

  /** Follows the event even when it is illegal, so one violation does not hide the next. */
  public Optional<Finding> apply(SeatEvent event) {
    Optional<Finding> finding =
        switch (event.type()) {
          case "SEAT_HELD" -> held(event);
          case "SEAT_FREED" -> freed(event);
          case "SEAT_SOLD" -> sold(event);
          default ->
              Optional.of(
                  Finding.brokenBy(
                      event, "I12", "history/unknown-event", "Unknown event " + event.type()));
        };
    state =
        switch (event.type()) {
          case "SEAT_HELD" -> new State.Held(event.holdId(), event.buyerId(), event.deadline());
          case "SEAT_SOLD" -> new State.Sold(event.ticketId(), event.buyerId());
          case "SEAT_FREED" -> new State.Free();
          default -> state;
        };
    return finding;
  }

  private Optional<Finding> held(SeatEvent event) {
    return switch (state) {
      case State.Free free -> withDeadline(event);
      case State.Held held when held.isOverAt(event.occurredAt()) -> withDeadline(event);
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

  private static Optional<Finding> withDeadline(SeatEvent event) {
    return event.deadline() != null
        ? Optional.empty()
        : Optional.of(
            Finding.brokenBy(
                event,
                "I6",
                "history/no-deadline",
                "Seat was given to hold " + event.holdId() + " without a deadline"));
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
