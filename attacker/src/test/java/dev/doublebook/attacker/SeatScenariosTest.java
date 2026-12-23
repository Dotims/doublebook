package dev.doublebook.attacker;

import static dev.doublebook.attacker.StubSale.NOTHING;
import static dev.doublebook.attacker.StubSale.hold;
import static dev.doublebook.attacker.StubSale.purchase;
import static dev.doublebook.attacker.StubSale.refused;
import static dev.doublebook.attacker.StubSale.tickets;
import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.StubSale.Answer;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SeatScenariosTest {

  private StubSale sale;
  private SeatScenarios scenarios;

  @BeforeEach
  void open() throws IOException {
    sale = new StubSale();
    scenarios = new SeatScenarios(sale.api());
  }

  @AfterEach
  void close() {
    sale.close();
  }

  @Test
  void sweepSaysNothingWhenTheCoreFails() throws Exception {
    sale.on("/api/v1/events/", NOTHING);

    assertThat(scenarios.sweep(4, 8).outcome()).isEqualTo(Outcome.UNCLEAR);
  }

  @Test
  void sweepHoldsWhenEverySeatIsSoldOnce() throws Exception {
    Set<String> taken = ConcurrentHashMap.newKeySet();
    sale.on(
        "/api/v1/events/",
        request -> {
          String seat = digits(request.body());
          return taken.add(seat) ? hold(seat) : refused("SEATS_TAKEN");
        });
    sale.on(
        "/api/v1/holds/",
        request -> {
          String seat = digits(request.path().substring("/api/v1/holds/".length()));
          return purchase("p" + seat, "PAID", Integer.valueOf(seat));
        });

    assertThat(scenarios.sweep(4, 8).outcome()).isEqualTo(Outcome.HELD);
  }

  @Test
  void raceSaysNothingWhenLosersGetServerErrors() throws Exception {
    oneWinner(NOTHING, "PAID");

    assertThat(scenarios.raceOneSeat(8).outcome()).isEqualTo(Outcome.UNCLEAR);
  }

  @Test
  void raceHoldsWhenOneBuyerWinsAndTheRestAreTurnedAway() throws Exception {
    oneWinner(refused("SEATS_TAKEN"), "PAID");

    assertThat(scenarios.raceOneSeat(8).outcome()).isEqualTo(Outcome.HELD);
  }

  @Test
  void raceSaysNothingWhenTheWinnerDoesNotGetToPay() throws Exception {
    oneWinner(refused("SEATS_TAKEN"), "FAILED");

    assertThat(scenarios.raceOneSeat(8).outcome()).isEqualTo(Outcome.UNCLEAR);
  }

  @Test
  void secondWinnerBreaksTheRuleEvenIfOthersGotNoAnswer() throws Exception {
    AtomicInteger holds = new AtomicInteger();
    sale.on("/api/v1/events/", request -> holds.incrementAndGet() <= 2 ? hold("h") : NOTHING);
    sale.on("/api/v1/holds/", refused("HOLD_LOST"));

    assertThat(scenarios.raceOneSeat(8).outcome()).isEqualTo(Outcome.BROKEN);
  }

  @Test
  void acceptedForeignTokenBreaksTheRule() {
    sale.on("/api/v1/events/", hold("h"));
    sale.on("/api/v1/holds/", purchase("p", "PAID", 1));
    sale.on("/api/v1/purchases/", purchase("p", "PAID", 1));
    sale.on("/api/v1/tickets", tickets(0));

    assertThat(scenarios.stealHold().outcome()).isEqualTo(Outcome.BROKEN);
  }

  @Test
  void seatThatIsGivenToTwoGroupsBreaksTheRule() throws Exception {
    sale.on(
        "/api/v1/events/",
        request -> new Answer(201, "{\"holdId\": \"h\"," + request.body().substring(1)));

    assertThat(scenarios.overlap(5).outcome()).isEqualTo(Outcome.BROKEN);
  }

  @ParameterizedTest
  @CsvSource({"1, HELD", "2, BROKEN", "0, UNCLEAR"})
  void requestThatWasRepeatedAfterHangingUpCountsOnce(int tickets, Outcome outcome)
      throws Exception {
    sale.on("/api/v1/events/", hold("h"));
    sale.on("/api/v1/holds/", purchase("p", "PAID", 1));
    sale.on("/api/v1/tickets", tickets(tickets));

    assertThat(scenarios.hangUp(3).outcome()).isEqualTo(outcome);
  }

  @ParameterizedTest
  @CsvSource({"1, HELD", "2, BROKEN", "0, UNCLEAR"})
  void seatThatExpiresGoesToOneBuyer(int buyers, Outcome outcome) throws Exception {
    AtomicInteger purchases = new AtomicInteger();
    sale.on("/api/v1/events/", hold("h"));
    sale.on(
        "/api/v1/holds/",
        request ->
            purchases.incrementAndGet() <= buyers
                ? purchase("p", "PAID", 1)
                : refused("HOLD_LOST"));

    assertThat(scenarios.expiredHold(3).outcome()).isEqualTo(outcome);
  }

  @ParameterizedTest
  @CsvSource({"00, BROKEN", "01, HELD"})
  void buyerWhoLetAHoldExpireHasToWait(String secondsLater, Outcome outcome) throws Exception {
    AtomicInteger holds = new AtomicInteger();
    sale.on(
        "/api/v1/events/",
        request ->
            holds.incrementAndGet() == 1
                ? new Answer(201, "{\"holdId\": \"h\", \"expiresAt\": \"2026-01-01T10:00:00Z\"}")
                : new Answer(
                    201,
                    "{\"holdId\": \"h\", \"serverTime\": \"2026-01-01T10:00:%sZ\"}"
                        .formatted(secondsLater)));

    assertThat(scenarios.reholdLoop().outcome()).isEqualTo(outcome);
  }

  private void oneWinner(Answer losers, String end) {
    AtomicInteger holds = new AtomicInteger();
    AtomicInteger checkouts = new AtomicInteger();
    sale.on("/api/v1/events/", request -> holds.incrementAndGet() == 1 ? hold("h") : losers);
    sale.on(
        "/api/v1/holds/",
        request ->
            checkouts.incrementAndGet() == 1 ? purchase("p", end) : refused("HOLD_CHECKED_OUT"));
  }

  private static String digits(String text) {
    return text.replaceAll("\\D", "");
  }
}
