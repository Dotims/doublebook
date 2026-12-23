package dev.doublebook.auditor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One line of the log that the edges write. */
sealed interface WireEntry {

  String edge();

  /**
   * How many attempts the edge had recorded at a moment.
   *
   * @param last the edge has stopped and records nothing more
   */
  record Count(String edge, long count, Instant at, boolean last) implements WireEntry {}

  /**
   * One request and the outcome of it.
   *
   * @param seq counts the attempts of this edge from 1
   * @param aboutSeats false if it does not ask to hold, buy or give back a seat
   * @param status 0 if the core did not answer
   * @param told what the visitor learned, null if it cannot or need not be compared with anything
   */
  record Attempt(String edge, long seq, boolean aboutSeats, int status, Told told)
      implements WireEntry {}

  sealed interface Told {}

  record Session(String session, UUID buyerId, Instant expiresAt) implements Told {}

  enum Operation {
    HOLD,
    CHECKOUT,
    /** Asks how a purchase is getting on. */
    LOOK,
    RELEASE
  }

  /**
   * A request about a hold or a purchase that succeeded.
   *
   * @param eventId null if neither the request nor the answer names it
   * @param tickets one for each seat in seats, or null
   * @param misfit why this cannot be the answer to that request, or null
   */
  record Answer(
      String edge,
      long seq,
      Instant at,
      Operation operation,
      String session,
      String key,
      Long eventId,
      UUID holdId,
      UUID purchaseId,
      List<Integer> seats,
      List<UUID> tickets,
      String misfit)
      implements Told {}
}
