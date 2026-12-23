package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface SeatClaimer {

  /** Runs inside the caller's transaction and returns the seats it could give to the hold. */
  List<Integer> claim(
      long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline);
}
