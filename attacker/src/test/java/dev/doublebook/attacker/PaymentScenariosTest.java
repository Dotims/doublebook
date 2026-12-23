package dev.doublebook.attacker;

import static dev.doublebook.attacker.StubSale.hold;
import static dev.doublebook.attacker.StubSale.purchase;
import static dev.doublebook.attacker.StubSale.refused;
import static dev.doublebook.attacker.StubSale.tickets;
import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.StubSale.Answer;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PaymentScenariosTest {

  private StubSale sale;
  private PaymentScenarios scenarios;

  @BeforeEach
  void open() throws IOException {
    sale = new StubSale();
    sale.on("/api/v1/events/", hold("h"));
    scenarios = new PaymentScenarios(sale.api());
  }

  @AfterEach
  void close() {
    sale.close();
  }

  @ParameterizedTest
  @CsvSource({
    "PAID, 1, HELD",
    "PAID, 2, BROKEN",
    "FAILED, 0, BROKEN",
    "FAILED, 1, BROKEN",
    "REFUNDED, 0, UNCLEAR",
    "PENDING, 0, UNCLEAR",
  })
  void moneyThatWasTakenHasToBecomeTickets(String end, int tickets, Outcome outcome)
      throws Exception {
    everyPurchaseEnds(end, tickets);

    assertThat(scenarios.providerTimeout(2).outcome()).isEqualTo(outcome);
    assertThat(scenarios.duplicateWebhook(2).outcome()).isEqualTo(outcome);
  }

  @ParameterizedTest
  @CsvSource({
    "REFUNDED, 0, HELD",
    "REFUNDED, 1, BROKEN",
    "PAID, 1, BROKEN",
    "FAILED, 0, BROKEN",
    "REFUND_PENDING, 0, UNCLEAR",
  })
  void halfOfThePriceHasToGoBack(String end, int tickets, Outcome outcome) throws Exception {
    everyPurchaseEnds(end, tickets);

    assertThat(scenarios.underpay(2).outcome()).isEqualTo(outcome);
  }

  private void everyPurchaseEnds(String end, int tickets) {
    sale.on("/api/v1/holds/", purchase("p", "PENDING"));
    sale.on("/api/v1/purchases/", purchase("p", end));
    sale.on("/api/v1/tickets", tickets(tickets));
  }

  @ParameterizedTest
  @CsvSource({
    "401, PENDING, 0, HELD",
    "204, PENDING, 0, BROKEN",
    "401, PAID, 1, BROKEN",
    "401, PAID, 0, UNCLEAR",
    "500, PENDING, 0, UNCLEAR",
  })
  void noticeOfAStrangerChangesNothing(int answer, String after, int tickets, Outcome outcome)
      throws Exception {
    noticesAreAnswered(answer, after);
    sale.on("/api/v1/tickets", request -> tickets(request.visitor() == 2 ? tickets : 0));

    assertThat(scenarios.forgedWebhook(2).outcome()).isEqualTo(outcome);
  }

  @Test
  void unknownNumberDoesNotHideATicket() throws Exception {
    noticesAreAnswered(401, "PENDING");
    sale.on("/api/v1/tickets", request -> request.visitor() == 1 ? refused("BUSY") : tickets(1));

    Scenarios.Result result = scenarios.forgedWebhook(2);

    assertThat(result.outcome()).isEqualTo(Outcome.BROKEN);
    assertThat(result.observed()).endsWith("tickets: unknown, 1");
  }

  private void noticesAreAnswered(int status, String openPurchaseAfterwards) {
    sale.on(
        "/api/v1/holds/",
        request ->
            request.body().contains("declined")
                ? purchase("declined", "FAILED")
                : purchase("open", "PENDING"));
    sale.on("/api/v1/purchases/declined", purchase("declined", "FAILED"));
    sale.on("/api/v1/purchases/open", purchase("open", openPurchaseAfterwards));
    sale.on("/api/v1/webhooks/payments", new Answer(status, ""));
  }

  @ParameterizedTest
  @CsvSource({
    "REFUNDED, 0, HELD",
    "FAILED, 0, BROKEN",
    "PAID, 1, BROKEN",
    "REFUND_PENDING, 0, UNCLEAR",
  })
  void lateMoneyGoesBack(String end, int tickets, Outcome outcome) throws Exception {
    sale.on(
        "/api/v1/holds/",
        request ->
            request.body().contains("late")
                ? purchase("late", "PENDING")
                : purchase("next", "PAID", 1));
    sale.on("/api/v1/purchases/late", purchase("late", end));
    sale.on("/api/v1/tickets", request -> tickets(request.visitor() == 1 ? tickets : 1));

    assertThat(scenarios.lateWebhook().outcome()).isEqualTo(outcome);
  }

  @ParameterizedTest
  @CsvSource({
    "true, false, HELD",
    "false, true, HELD",
    "true, true, BROKEN",
    "false, false, UNCLEAR"
  })
  void seatIsEitherPaidForOrGivenBack(boolean paid, boolean givenBack, Outcome outcome)
      throws Exception {
    sale.on(
        "/api/v1/holds/",
        request -> {
          boolean checkout = request.path().endsWith("/checkout");
          if (checkout) {
            return paid ? purchase("p", "PAID", 1) : refused("HOLD_LOST");
          }
          return givenBack ? new Answer(204, "") : refused("HOLD_CHECKED_OUT");
        });

    assertThat(scenarios.releaseWhilePaying(3).outcome()).isEqualTo(outcome);
  }
}
