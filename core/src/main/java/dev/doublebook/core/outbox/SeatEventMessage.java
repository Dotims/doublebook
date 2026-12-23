package dev.doublebook.core.outbox;

import java.time.Instant;
import java.util.UUID;

/** One change of one seat, as other services see it. Consumers keep the highest version. */
record SeatEventMessage(
    long event,
    int seat,
    long version,
    String type,
    Instant at,
    UUID hold,
    Instant deadline,
    UUID ticket,
    UUID buyer) {}
