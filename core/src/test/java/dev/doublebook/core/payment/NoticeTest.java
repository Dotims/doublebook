package dev.doublebook.core.payment;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.TestProvider;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.PurchaseView.Step;
import dev.doublebook.core.sale.HoldService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/** Anybody can send a notice. Only the provider can make the sale ask, and nobody decides. */
class NoticeTest extends IntegrationTest {

  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @Autowired Catalog catalog;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired PurchaseQueries purchases;

  @Value("${local.server.port}")
  int port;

  private UUID buyer;
  private UUID purchase;

  /** A purchase the provider has not heard of yet. */
  @BeforeEach
  void begin() {
    long event = catalog.createEvent("notice", Catalog.Layout.single(1), 60, 5000);
    buyer = newBuyer();
    UUID hold = holds.create(buyer, event, List.of(1), key()).body().holdId();
    purchase = checkouts.begin(buyer, hold, "declined", key()).body();
  }

  @Test
  void noticeWithoutTheProvidersSignatureHasNoEffect() throws Exception {
    String body = notice("evt_forged_1", "payment.captured");
    long now = Instant.now().getEpochSecond();
    String good = sign(TestProvider.webhookSecret(), now, body);

    assertThat(send(sign("a guess", now, body), body)).isEqualTo(401);
    assertThat(send(good, body.replace("captured", "refunded"))).isEqualTo(401);
    assertThat(send(good.replace("t=" + now, "t=" + (now + 1)), body)).isEqualTo(401);
    assertThat(send(sign(TestProvider.webhookSecret(), now - 301, body), body)).isEqualTo(401);
    assertThat(send("", body)).isEqualTo(401);
    assertThat(send("t=1,v1=zz", body)).isEqualTo(401);
    assertThat(send(null, body)).isEqualTo(400);

    assertThat(story()).containsExactly("PENDING");
  }

  @Test
  void signedNoticeMakesTheSaleAskButDoesNotAnswerForTheProvider() throws Exception {
    // It says that the money was taken. The provider, asked about it, declines the card.
    assertThat(sendSigned(notice("evt_lying_1", "payment.captured"))).isEqualTo(204);

    awaitEnd();

    assertThat(view().status()).isEqualTo("FAILED");
    assertThat(view().tickets()).isEmpty();
  }

  @Test
  void noticeThatIsRepeatedMakesTheSaleAskOnce() throws Exception {
    String notice = notice("evt_again_1", "payment.captured");
    assertThat(sendSigned(notice)).isEqualTo(204);
    awaitEnd();
    // From here on only the news that money was taken can make the sale ask again.
    int wakes = wakes();

    assertThat(sendSigned(notice)).isEqualTo(204);
    assertThat(sendSigned(notice)).isEqualTo(204);

    assertThat(wakes()).isEqualTo(wakes);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "[]",
        "nonsense",
        "{}",
        "{\"id\": \"evt_12345678\", \"type\": \"payment.captured\"}",
        "{\"id\": \"evt_12345678\", \"type\": \"payment.captured\", \"payment\": {}}",
        "{\"id\": \"e\", \"type\": \"payment.captured\", \"payment\": {\"reference\": \"%s\"}}",
        "{\"id\": \"evt_12345678\", \"type\": \"other\", \"payment\": {\"reference\": \"%s\"}}"
      })
  void incompleteNoticeIsRefused(String body) throws Exception {
    assertThat(sendSigned(body.formatted(purchase))).isEqualTo(400);

    assertThat(story()).containsExactly("PENDING");
  }

  @Test
  void noticeAboutAPurchaseThatIsGoneIsAcceptedSoItIsNotSentAgain() throws Exception {
    purchase = UUID.randomUUID();

    assertThat(sendSigned(notice("evt_gone_123", "payment.captured"))).isEqualTo(204);
  }

  private void awaitEnd() throws InterruptedException {
    Instant end = Instant.now().plusSeconds(30);
    while (view().status().equals("PENDING")) {
      assertThat(Instant.now()).isBefore(end);
      Thread.sleep(20);
    }
  }

  private int wakes() {
    return jdbc.sql("SELECT wakes FROM payment WHERE purchase_id = :id")
        .param("id", purchase)
        .query(Integer.class)
        .single();
  }

  private PurchaseView view() {
    return purchases.purchase(purchase, buyer).orElseThrow();
  }

  private List<String> story() {
    return view().history().stream().map(Step::what).toList();
  }

  private String notice(String id, String type) {
    return """
    {"id": "%s", "type": "%s", "payment": {"reference": "%s", "status": "captured"}}
    """
        .formatted(id, type, purchase);
  }

  private int sendSigned(String body) throws Exception {
    long now = Instant.now().getEpochSecond();
    return send(sign(TestProvider.webhookSecret(), now, body), body);
  }

  private static String sign(String secret, long seconds, String body) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256"));
    byte[] hash = mac.doFinal((seconds + "." + body).getBytes(UTF_8));
    return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(hash);
  }

  private int send(String signature, String body) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/webhooks/payments"))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body));
    if (signature != null) {
      request.header("Payment-Signature", signature);
    }
    return HTTP.send(request.build(), BodyHandlers.discarding()).statusCode();
  }
}
