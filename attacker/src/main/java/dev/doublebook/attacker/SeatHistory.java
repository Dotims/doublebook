package dev.doublebook.attacker;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Judges what buyers were told about one seat, without asking the core or the auditor. The question
 * is whether a sale that serves one request after the other could have given the same answers. It
 * is settled by looking for such an order. An order has to respect time: a request that was sent
 * after another one had been answered comes later.
 */
final class SeatHistory {

  /** What an answer says about the seat. */
  sealed interface Fact {}

  record Held(String hold, Instant deadline) implements Fact {}

  /** The hold was checked out, so it lasts longer. */
  record Extended(String hold, Instant deadline) implements Fact {}

  record Sold(String hold) implements Fact {}

  /** The hold has ended without a sale. By then the seat may have gone to somebody else. */
  record Ended(String hold) implements Fact {}

  /** A buyer was told that the seat is not available. */
  record Refused() implements Fact {}

  /** A buyer was told that this hold is over, and has not ended it. */
  record Lost(String hold) implements Fact {}

  /** What the seat map showed: FREE, HELD or SOLD. */
  record Seen(String status) implements Fact {}

  /**
   * @param from when the request was sent for the first time
   * @param until when its answer arrived
   */
  record Answer(Instant from, Instant until, Fact fact) {}

  private sealed interface State {}

  private record Free() implements State {}

  private record Taken(String hold, Instant deadline) implements State {}

  private record Gone(String hold) implements State {}

  private record Position(State state, BitSet placed) {}

  private final List<Answer> answers;
  private final Duration clockError;
  private final Set<Position> tried = new HashSet<>();
  private Position furthest = new Position(new Free(), new BitSet());

  private SeatHistory(List<Answer> answers, Duration clockError) {
    this.answers = answers.stream().sorted(Comparator.comparing(Answer::from)).toList();
    this.clockError = clockError;
  }

  /**
   * @param clockError how far a deadline may be off, by the clock that measured the answers
   * @return why no order fits, or nothing if there is one
   */
  static Optional<String> problem(List<Answer> answers, Duration clockError) {
    SeatHistory history = new SeatHistory(answers, clockError);
    return history.fits(new Free(), new BitSet())
        ? Optional.empty()
        : Optional.of(history.explanation());
  }

  private boolean fits(State state, BitSet before) {
    BitSet placed = (BitSet) before.clone();
    placeWhatChangesNothing(state, placed);
    Position position = new Position(state, placed);
    if (placed.cardinality() > furthest.placed().cardinality()) {
      furthest = position;
    }
    if (placed.cardinality() == answers.size()) {
      return true;
    }
    if (!tried.add(position)) {
      return false;
    }
    for (int i : next(placed)) {
      Answer answer = answers.get(i);
      if (!changesNothing(answer.fact()) && objection(answer, state) == null) {
        BitSet more = (BitSet) placed.clone();
        more.set(i);
        if (fits(after(answer.fact(), state), more)) {
          return true;
        }
      }
    }
    return false;
  }

  /** Such an answer is placed as soon as it fits, because that takes nothing from the others. */
  private void placeWhatChangesNothing(State state, BitSet placed) {
    boolean again = true;
    while (again) {
      again = false;
      for (int i : next(placed)) {
        Answer answer = answers.get(i);
        if (changesNothing(answer.fact()) && objection(answer, state) == null) {
          placed.set(i);
          again = true;
        }
      }
    }
  }

  /** What can come next: requests that were sent before any of the open ones was answered. */
  private List<Integer> next(BitSet placed) {
    Instant firstEnd = Instant.MAX;
    List<Integer> next = new ArrayList<>();
    for (int i = placed.nextClearBit(0); i < answers.size(); i = placed.nextClearBit(i + 1)) {
      Answer answer = answers.get(i);
      if (answer.from().isAfter(firstEnd)) {
        break;
      }
      next.add(i);
      firstEnd = answer.until().isBefore(firstEnd) ? answer.until() : firstEnd;
    }
    Instant limit = firstEnd;
    next.removeIf(i -> answers.get(i).from().isAfter(limit));
    return next;
  }

  private static boolean changesNothing(Fact fact) {
    return fact instanceof Refused || fact instanceof Lost || fact instanceof Seen;
  }

  private static State after(Fact fact, State state) {
    return switch (fact) {
      case Held held -> new Taken(held.hold(), held.deadline());
      case Extended extended -> new Taken(extended.hold(), extended.deadline());
      case Sold sold -> new Gone(sold.hold());
      case Ended ended -> owns(ended.hold(), state) ? new Free() : state;
      case Refused refused -> state;
      case Lost lost -> state;
      case Seen seen -> state;
    };
  }

  /** Why the answer is wrong in this state, or null if it is right. */
  private String objection(Answer answer, State state) {
    return switch (answer.fact()) {
      case Held held -> state instanceof Free || mayBeOver(answer, state) ? null : owner(state);
      case Extended extended -> owns(extended.hold(), state) ? null : owner(state);
      case Sold sold -> owns(sold.hold(), state) ? null : owner(state);
      case Ended ended ->
          state instanceof Gone gone && gone.hold().equals(ended.hold()) ? owner(state) : null;
      case Refused refused -> certainlyFree(answer, state) ? "it was free" : null;
      case Lost lost -> owns(lost.hold(), state) && !mayBeOver(answer, state) ? owner(state) : null;
      case Seen seen ->
          switch (seen.status()) {
            case "FREE" -> state instanceof Free || mayBeOver(answer, state) ? null : owner(state);
            case "SOLD" -> state instanceof Gone ? null : owner(state);
            default ->
                state instanceof Taken && !certainlyFree(answer, state) ? null : owner(state);
          };
    };
  }

  private static boolean owns(String hold, State state) {
    return state instanceof Taken taken && taken.hold().equals(hold);
  }

  /** The deadline may have passed by the time of the answer. */
  private boolean mayBeOver(Answer answer, State state) {
    return state instanceof Taken taken
        && !answer.until().plus(clockError).isBefore(taken.deadline());
  }

  /** Nobody had it, or the last hold was over before the request was sent. */
  private boolean certainlyFree(Answer answer, State state) {
    return state instanceof Free
        || state instanceof Taken taken
            && !answer.from().minus(clockError).isBefore(taken.deadline());
  }

  private static String owner(State state) {
    return switch (state) {
      case Free free -> "it was free";
      case Taken taken -> "it belonged to %s until %s".formatted(taken.hold(), taken.deadline());
      case Gone gone -> "it was sold to " + gone.hold();
    };
  }

  private String explanation() {
    return next(furthest.placed()).stream()
        .map(answers::get)
        .map(answer -> {
          String objection = objection(answer, furthest.state());
          return "%s between %s and %s, but %s"
              .formatted(
                  answer.fact(),
                  answer.from(),
                  answer.until(),
                  objection == null ? "nothing fits after that" : objection);
        })
        .collect(
            Collectors.joining(
                "; ",
                "%d of %d answers fit, then: "
                    .formatted(furthest.placed().cardinality(), answers.size()),
                ""));
  }
}
