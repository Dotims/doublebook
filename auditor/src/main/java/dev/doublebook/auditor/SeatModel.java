package dev.doublebook.auditor;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/** The auditor's own idea of a seat. It is written without looking at the core's code. */
public final class SeatModel {

  public sealed interface State {
    record Free() implements State {}

    record Held(UUID hold, UUID buyer, OffsetDateTime deadline) implements State {}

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
                  Finding.onSeat(
                      "I12", "history/unknown-event", event, "Unknown event " + event.type()));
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
      case State.Free free -> Optional.empty();
      case State.Held held when !event.occurredAt().isBefore(held.deadline()) -> Optional.empty();
      case State.Held held ->
          Optional.of(
              Finding.onSeat(
                  "I2",
                  "history/held-while-held",
                  event,
                  "Seat was given to hold "
                      + event.holdId()
                      + " while hold "
                      + held.hold()
                      + " was live until "
                      + held.deadline()));
      case State.Sold sold ->
          Optional.of(
              Finding.onSeat(
                  "I1",
                  "history/held-while-sold",
                  event,
                  "Seat was given to hold "
                      + event.holdId()
                      + " although ticket "
                      + sold.ticket()
                      + " is valid"));
    };
  }

  private Optional<Finding> freed(SeatEvent event) {
    if (state instanceof State.Held held && held.hold().equals(event.holdId())) {
      return Optional.empty();
    }
    return Optional.of(
        Finding.onSeat(
            "I2",
            "history/freed-by-non-owner",
            event,
            "Seat was freed for hold " + event.holdId() + " which did not own it"));
  }

  private Optional<Finding> sold(SeatEvent event) {
    return switch (state) {
      case State.Held held when held.hold().equals(event.holdId()) -> Optional.empty();
      case State.Sold sold ->
          Optional.of(
              Finding.onSeat(
                  "I1",
                  "history/sold-twice",
                  event,
                  "Ticket "
                      + event.ticketId()
                      + " was issued although ticket "
                      + sold.ticket()
                      + " is valid"));
      default ->
          Optional.of(
              Finding.onSeat(
                  "I2",
                  "history/sold-to-non-owner",
                  event,
                  "Ticket "
                      + event.ticketId()
                      + " was issued to a hold that did not own the seat"));
    };
  }
}
