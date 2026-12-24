package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.SeatHistory.Answer;
import dev.doublebook.attacker.SeatHistory.Ended;
import dev.doublebook.attacker.SeatHistory.Extended;
import dev.doublebook.attacker.SeatHistory.Fact;
import dev.doublebook.attacker.SeatHistory.Held;
import dev.doublebook.attacker.SeatHistory.Lost;
import dev.doublebook.attacker.SeatHistory.Refused;
import dev.doublebook.attacker.SeatHistory.Seen;
import dev.doublebook.attacker.SeatHistory.Sold;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Answers about one seat, written by hand. Times are seconds, and a hold of Ann or Bob lasts 100.
 */
class SeatHistoryTest {

  private static final Instant START = Instant.parse("2026-01-01T12:00:00Z");

  private final List<Answer> answers = new ArrayList<>();

  @Test
  void saleFromTheHoldToTheTicketMakesSense() {
    told(1, 2, held("ann", 100));
    told(3, 4, new Refused());
    told(5, 6, new Seen("HELD"));
    told(7, 8, new Extended("ann", at(250)));
    told(7, 20, new Sold("ann"));
    told(21, 22, new Refused());
    told(23, 24, new Seen("SOLD"));

    assertThat(problem()).isEmpty();
  }

  @Test
  void seatIsNotSoldTwice() {
    told(1, 2, held("ann", 100));
    told(3, 4, new Sold("ann"));
    told(110, 111, held("bob", 210));

    assertThat(problem()).get().asString().contains("it was sold to ann");
  }

  @Test
  void heldSeatIsNotGivenToSomebodyElse() {
    told(1, 2, held("ann", 100));
    told(50, 51, held("bob", 150));

    assertThat(problem()).get().asString().contains("it belonged to ann until");
  }

  @Test
  void seatIsFreeAgainAfterTheDeadline() {
    told(1, 2, held("ann", 100));
    told(99, 101, held("bob", 200));
    told(102, 103, new Lost("ann"));

    assertThat(problem()).isEmpty();
  }

  @Test
  void ownerWhoWasTakenOverCannotBuy() {
    told(1, 2, held("ann", 100));
    told(101, 102, held("bob", 201));
    told(103, 104, new Sold("ann"));

    assertThat(problem()).get().asString().contains("it belonged to bob until");
  }

  @Test
  void freeSeatIsNotRefused() {
    told(1, 2, held("ann", 100));
    told(3, 4, new Ended("ann"));
    told(5, 6, new Refused());

    assertThat(problem()).get().asString().contains("it was free");
  }

  @Test
  void refusalIsFineIfTheSeatWasTakenAtSomeMomentOfTheRequest() {
    told(1, 2, held("ann", 100));
    told(3, 10, new Ended("ann"));
    told(5, 6, new Refused());
    told(7, 8, held("bob", 107));

    assertThat(problem()).isEmpty();
  }

  @Test
  void refusalAfterTheDeadlineIsWrong() {
    told(1, 2, held("ann", 100));
    told(110, 111, new Refused());

    assertThat(problem()).get().asString().contains("it was free");
  }

  @Test
  void holdIsNotTakenAwayBeforeItsEnd() {
    told(1, 2, held("ann", 100));
    told(50, 51, new Lost("ann"));

    assertThat(problem()).get().asString().contains("it belonged to ann until");
  }

  @Test
  void moneyIsNotGivenBackForASeatThatWasSold() {
    told(1, 2, held("ann", 100));
    told(3, 9, new Sold("ann"));
    told(3, 9, new Ended("ann"));

    assertThat(problem()).isPresent();
  }

  @Test
  void seatMapShowsWhatIsTrue() {
    told(1, 2, held("ann", 100));
    told(3, 4, new Seen("FREE"));
    assertThat(problem()).isPresent();

    answers.clear();
    told(1, 2, held("ann", 100));
    told(3, 4, new Seen("SOLD"));
    assertThat(problem()).isPresent();

    answers.clear();
    told(1, 2, held("ann", 100));
    told(110, 111, new Seen("HELD"));
    assertThat(problem()).isPresent();
  }

  /** Bob is told about his hold first, although it can only have come after the end of Ann's. */
  @Test
  void orderOfTheAnswersIsNotTheOrderOfTheEvents() {
    told(1, 2, held("ann", 100));
    told(4, 6, held("bob", 105));
    told(3, 20, new Ended("ann"));
    told(5, 21, new Refused());

    assertThat(problem()).isEmpty();
  }

  @Test
  void deadlineIsAsExactAsTheClocks() {
    told(1, 2, held("ann", 100));
    told(97, 98, held("bob", 197));

    assertThat(SeatHistory.problem(answers, Duration.ofSeconds(1))).isPresent();
    assertThat(SeatHistory.problem(answers, Duration.ofSeconds(2))).isEmpty();
  }

  private void told(int from, int until, Fact fact) {
    answers.add(new Answer(at(from), at(until), fact));
  }

  private static Held held(String hold, int deadline) {
    return new Held(hold, at(deadline));
  }

  private Optional<String> problem() {
    return SeatHistory.problem(answers, Duration.ZERO);
  }

  private static Instant at(int second) {
    return START.plusSeconds(second);
  }
}
