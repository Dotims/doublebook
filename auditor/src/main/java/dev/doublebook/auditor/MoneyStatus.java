package dev.doublebook.auditor;

import java.time.Instant;

/**
 * How much of the provider's ledger the auditor has seen, and what was in it.
 *
 * @param unchecked payments that nothing can be compared with, because their event is gone or the
 *     provider has lost its record of them
 * @param completeUntil everything the provider wrote before this moment has been read
 */
public record MoneyStatus(
    long payments,
    long capturedCents,
    long refundedCents,
    long unchecked,
    Instant completeUntil,
    double lagSeconds) {}
