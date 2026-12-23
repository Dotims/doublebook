package dev.doublebook.core.sale;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.api.Phases;
import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class HoldService {

  public static final int MAX_SEATS_PER_HOLD = 4;

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final Idempotency idempotency;
  private final SeatClaimer claimer;
  private final SeatFreer freer;
  private final SaleQueries queries;

  HoldService(
      JdbcClient jdbc,
      TransactionTemplate tx,
      Idempotency idempotency,
      SeatClaimer claimer,
      SeatFreer freer,
      SaleQueries queries) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.idempotency = idempotency;
    this.claimer = claimer;
    this.freer = freer;
    this.queries = queries;
  }

  /** All seats or none. A failed claim rolls back, so it leaves no trace and can be retried. */
  public Outcome<HoldView> create(UUID buyerId, long eventId, List<Integer> requested, String key) {
    List<Integer> seats = requested.stream().distinct().sorted().toList();
    if (seats.isEmpty() || seats.size() > MAX_SEATS_PER_HOLD) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "A hold takes 1 to 4 seats");
    }
    Idempotency.requireValid(key);
    SeatClaimer.Look look =
        claimer
            .look(eventId, seats, buyerId, key)
            .orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "No such event"));
    Phases.mark("look");
    if (seats.getFirst() < 1 || seats.getLast() > look.eventSeats()) {
      throw new ApiException(HttpStatus.NOT_FOUND, "SEAT_NOT_FOUND", "No such seat");
    }
    if (look.decisive() && look.closed()) {
      throw new ApiException(HttpStatus.CONFLICT, "SALE_CLOSED", "This sale has ended");
    }
    // Most losers of a popular seat leave here, before anything is written or locked.
    if (look.decisive() && !look.taken().isEmpty()) {
      throw seatsTaken(look.taken(), "look");
    }

    try {
      return tx.execute(status -> insertAndClaim(buyerId, eventId, seats, key));
    } finally {
      Phases.mark("end");
    }
  }

  private Outcome<HoldView> insertAndClaim(
      UUID buyerId, long eventId, List<Integer> seats, String key) {
    Phases.mark("connection");
    Optional<UUID> earlier = idempotency.begin(buyerId, key, "HOLD", eventId + "|" + seats);
    if (earlier.isPresent()) {
      return new Outcome<>(queries.hold(earlier.get(), buyerId).orElseThrow(), true);
    }

    // The partial unique index allows 1 live hold per buyer and event.
    HoldView hold =
        jdbc.sql(
                """
                INSERT INTO hold (id, event_id, buyer_id, seat_nos, status, created_at,
                                  expires_at)
                SELECT uuidv7(), e.id, :buyerId, ARRAY[:seats]::int[], 'ACTIVE', t.now,
                       t.now + make_interval(secs => e.hold_ttl_s)
                  FROM event e CROSS JOIN (SELECT db_now() AS now) t
                 WHERE e.id = :eventId
                ON CONFLICT (event_id, buyer_id) WHERE status = 'ACTIVE' DO NOTHING
                RETURNING id, event_id, seat_nos, status, expires_at,
                          created_at AS server_time
                """)
            .param("buyerId", buyerId)
            .param("seats", seats)
            .param("eventId", eventId)
            .query(SaleQueries::holdView)
            .optional()
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.CONFLICT, "HOLD_LIMIT", "You already hold seats for this event"));
    Phases.mark("write");

    List<Integer> claimed = claimer.claim(eventId, seats, hold.holdId(), buyerId, hold.expiresAt());
    if (claimed.size() != seats.size()) {
      List<Integer> taken = new ArrayList<>(seats);
      taken.removeAll(claimed);
      throw seatsTaken(taken, "guard");
    }
    idempotency.complete(buyerId, key, hold.holdId());
    return new Outcome<>(hold, false);
  }

  /**
   * @param refusedBy "look" if the seats were already gone when the request came in, "guard" if it
   *     lost the race for them
   */
  private static ApiException seatsTaken(List<Integer> taken, String refusedBy) {
    return new ApiException(
        HttpStatus.CONFLICT,
        "SEATS_TAKEN",
        "Some seats are not available",
        Map.of("taken", taken, "refusedBy", refusedBy));
  }

  public void release(UUID buyerId, UUID holdId) {
    tx.executeWithoutResult(status -> {
      int ended =
          jdbc.sql(
                  """
                  UPDATE hold SET status = 'RELEASED', ended_at = db_now()
                   WHERE id = :holdId AND buyer_id = :buyerId AND status = 'ACTIVE'
                  """)
              .param("holdId", holdId)
              .param("buyerId", buyerId)
              .update();
      if (ended == 0) {
        throw new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "No such live hold");
      }
      freer.free(holdId, buyerId, "RELEASED");
    });
  }
}
