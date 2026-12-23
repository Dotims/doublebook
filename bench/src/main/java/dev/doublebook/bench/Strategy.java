package dev.doublebook.bench;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.sale.HoldService;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;

/** The core's real hold service with one way of claiming seats plugged in. */
final class Strategy {

  /** What the buyer learns. The seats are the ones that were taken, empty if the hold succeeded. */
  record Answer(boolean held, List<Integer> taken) {
    static final Answer HELD = new Answer(true, List.of());

    static Answer refused(List<Integer> taken) {
      return new Answer(false, taken);
    }
  }

  record Attempt(Answer answer, int conflicts, int deadlocks) {}

  /** Something that may refuse a buyer before the core is asked. */
  interface Gate {
    Answer hold(long event, List<Integer> seats, Supplier<Answer> claim);
  }

  static final Gate OPEN = (event, seats, claim) -> claim.get();

  private static final int MAX_TRIES = 100;

  final String name;
  private final HoldService holds;
  private final SwitchableClaimer slot;
  private final SwitchableClaimer.Claim claim;
  private final boolean refuseEarly;
  private final Gate gate;

  Strategy(
      String name,
      HoldService holds,
      SwitchableClaimer slot,
      SwitchableClaimer.Claim claim,
      boolean refuseEarly,
      Gate gate) {
    this.name = name;
    this.holds = holds;
    this.slot = slot;
    this.claim = claim;
    this.refuseEarly = refuseEarly;
    this.gate = gate;
  }

  /** Call between runs, never during one. */
  void activate() {
    slot.use(claim, refuseEarly);
  }

  Attempt hold(UUID buyer, long event, List<Integer> seats) {
    int conflicts = 0;
    int deadlocks = 0;
    for (int i = 0; i < MAX_TRIES; i++) {
      try {
        Answer answer = gate.hold(event, seats, () -> create(buyer, event, seats));
        return new Attempt(answer, conflicts, deadlocks);
      } catch (Claimers.StaleRead e) {
        conflicts++;
      } catch (DataAccessException e) {
        switch (sqlState(e)) {
          case "40001" -> conflicts++;
          case "40P01" -> deadlocks++;
          default -> throw e;
        }
      }
    }
    throw new IllegalStateException(name + " gave up after " + MAX_TRIES + " tries");
  }

  @SuppressWarnings("unchecked")
  private Answer create(UUID buyer, long event, List<Integer> seats) {
    try {
      holds.create(buyer, event, seats, UUID.randomUUID().toString());
      return Answer.HELD;
    } catch (ApiException e) {
      if (e.code().equals("SEATS_TAKEN")) {
        return Answer.refused((List<Integer>) e.details().get("taken"));
      }
      throw e;
    }
  }

  private static String sqlState(Throwable error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof SQLException sql && sql.getSQLState() != null) {
        return sql.getSQLState();
      }
    }
    return "";
  }
}
