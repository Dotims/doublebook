package dev.doublebook.core.sale;

import java.util.List;
import java.util.UUID;

public interface SeatSeller {

  record IssuedTicket(int seatNo, UUID ticketId) {}

  /**
   * Runs inside the caller's transaction and issues a ticket for every seat the hold still owns.
   */
  List<IssuedTicket> sell(long eventId, UUID holdId, UUID buyerId, UUID purchaseId);
}
