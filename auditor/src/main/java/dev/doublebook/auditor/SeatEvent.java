package dev.doublebook.auditor;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One row of the core's event table, as the auditor reads it.
 *
 * @param maxLife how long a hold may live in this sale, whatever happens to it. Null like the next
 *     one if the sale is gone
 * @param coolDown how long a buyer has to stay away from a seat after a hold for it has expired
 */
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
    OffsetDateTime deadline,
    Duration maxLife,
    Duration coolDown) {}
