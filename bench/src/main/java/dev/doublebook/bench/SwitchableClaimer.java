package dev.doublebook.bench;

import dev.doublebook.core.sale.SeatClaimer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Lets one warm application context serve every strategy. */
final class SwitchableClaimer implements SeatClaimer {

  private volatile SeatClaimer current;

  SwitchableClaimer(SeatClaimer initial) {
    this.current = initial;
  }

  void use(SeatClaimer claimer) {
    current = claimer;
  }

  @Override
  public List<Integer> claim(
      long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline) {
    return current.claim(eventId, seats, holdId, buyerId, deadline);
  }
}
