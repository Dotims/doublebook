package dev.doublebook.bench;

import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.sale.SeatClaimer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Lets one warm application context serve every strategy. */
final class SwitchableClaimer implements SeatClaimer {

  /** The one step in which the strategies differ. */
  interface Claim {
    List<Integer> claim(
        long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline);
  }

  private final SeatClaimer production;
  private final Catalog catalog;
  private volatile Claim current;
  private volatile boolean refuseEarly;

  SwitchableClaimer(SeatClaimer production, Catalog catalog) {
    this.production = production;
    this.catalog = catalog;
    use(production::claim, true);
  }

  void use(Claim claim, boolean early) {
    current = claim;
    refuseEarly = early;
  }

  @Override
  public Optional<Look> look(long eventId, List<Integer> seats, UUID buyerId, String key) {
    return refuseEarly
        ? production.look(eventId, seats, buyerId, key)
        : catalog.event(eventId).map(event -> new Look(event.seats(), false, List.of(), false));
  }

  @Override
  public List<Integer> claim(
      long eventId, List<Integer> seats, UUID holdId, UUID buyerId, OffsetDateTime deadline) {
    return current.claim(eventId, seats, holdId, buyerId, deadline);
  }
}
