package dev.doublebook.auditor;

/**
 * A violated invariant. It is either one event that broke a rule, or a condition that lasts until
 * it is repaired, and then the domain event id is null.
 */
public record Finding(
    String invariant,
    String checkId,
    String subject,
    Long eventId,
    Integer seatNo,
    Long domainEventId,
    String message,
    String detailsJson) {

  static Finding brokenBy(SeatEvent event, String invariant, String checkId, String message) {
    return new Finding(
        invariant,
        checkId,
        subject(event.eventId(), event.seatNo()),
        event.eventId(),
        event.seatNo(),
        event.id(),
        message,
        "{\"domainEventId\": " + event.id() + "}");
  }

  static Finding condition(
      String invariant,
      String checkId,
      Long eventId,
      Integer seatNo,
      String message,
      String detailsJson) {
    String subject = eventId == null ? detailsJson : subject(eventId, seatNo);
    return new Finding(invariant, checkId, subject, eventId, seatNo, null, message, detailsJson);
  }

  private static String subject(Long eventId, Integer seatNo) {
    return "event " + eventId + (seatNo == null ? "" : " seat " + seatNo);
  }
}
