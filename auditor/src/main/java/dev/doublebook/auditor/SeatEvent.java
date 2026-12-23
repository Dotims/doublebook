package dev.doublebook.auditor;

import java.time.OffsetDateTime;
import java.util.UUID;

/** One row of the core's event table, as the auditor reads it. */
public record SeatEvent(
    long id,
    String type,
    long eventId,
    int seatNo,
    long seatVersion,
    UUID holdId,
    UUID ticketId,
    UUID buyerId,
    OffsetDateTime occurredAt,
    OffsetDateTime deadline) {}
