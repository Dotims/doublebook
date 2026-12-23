package dev.doublebook.auditor;

import java.time.Instant;

/**
 * How much of the log of the edges the auditor has seen, and what was in it.
 *
 * @param attempts requests about seats, whatever became of them
 * @param unanswered attempts whose outcome the visitor was not told
 * @param missing attempts that an edge has recorded and the auditor never got to read
 * @param unchecked successes that nothing can be compared with, because their event is gone
 * @param edgesLost edges that stopped without closing their log
 * @param completeUntil every attempt before this moment has been read, except the missing ones
 */
public record WireStatus(
    long attempts,
    long granted,
    long refused,
    long unanswered,
    long missing,
    long unchecked,
    long edgesLost,
    Instant completeUntil,
    double lagSeconds) {}
