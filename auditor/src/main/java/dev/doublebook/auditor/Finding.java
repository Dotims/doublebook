package dev.doublebook.auditor;

/** A violated invariant. The subject makes the same violation count once. */
public record Finding(
    String invariant,
    String checkId,
    String subject,
    Long eventId,
    Integer seatNo,
    String message,
    String detailsJson) {

  static Finding onSeat(String invariant, String checkId, SeatEvent event, String message) {
    return new Finding(
        invariant,
        checkId,
        "event " + event.eventId() + " seat " + event.seatNo(),
        event.eventId(),
        event.seatNo(),
        message,
        "{\"domainEventId\": " + event.id() + "}");
  }
}
