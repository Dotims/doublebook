package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SeatClaimer {

  /**
   * What is known about a request before anything is written.
   *
   * @param taken the requested seats that are not available right now
   * @param decisive true if this is a new request of a known buyer without a live hold, so taken
   *     seats or a closed sale are the only answer it can get
   */
  record Look(int eventSeats, boolean closed, List<Integer> taken, boolean decisive) {}

  /** One read without a lock. It can turn a request away early. It never grants anything. */
  Optional<Look> look(long eventId, List<Integer> seats, UUID buyerId, String key);

  /** Runs inside the caller's transaction and returns the seats it could give to the hold. */
  List<Integer> claim(
      long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline);
}
