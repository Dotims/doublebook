package dev.doublebook.core.sale;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface SeatExtender {

  /**
   * Runs inside the caller's transaction and gives the seats of a hold a new deadline. Returns how
   * many seats the hold still owns.
   */
  int extend(UUID holdId, UUID buyerId, OffsetDateTime deadline);
}
