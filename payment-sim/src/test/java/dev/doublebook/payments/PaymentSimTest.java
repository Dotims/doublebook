package dev.doublebook.payments;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Over HTTP, as the sale and the auditor use it. */
class PaymentSimTest {

  private static final String SECRET = "shared-with-the-merchant";

  private record Reply(int status, JsonNode body) {}

  private record Received(String signature, String body) {}

  private final JsonMapper json = JsonMapper.builder().build();
  private final HttpClient http = HttpClient.newHttpClient();
  private final List<Received> received = Collections.synchronizedList(new ArrayList<>());

  @TempDir private Path dir;
  private HttpServer merchant;
  private volatile int merchantAnswers = 204;
  private Duration patience = Duration.ofSeconds(30);
  private PaymentSim sim;

  @BeforeEach
  void start() throws IOException {
    merchant = HttpServer.create(new InetSocketAddress(0), 0);
    merchant.createContext(
        "/notices",
        exchange -> {
          received.add(
              new Received(
                  exchange.getRequestHeaders().getFirst("Payment-Signature"),
                  new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
          exchange.sendResponseHeaders(merchantAnswers, -1);
          exchange.close();
        });
    merchant.start();
    open();
  }

  private void open() throws IOException {
    sim =
        PaymentSim.start(
            new PaymentSim.Settings(
                0,
                dir.resolve("ledger.jsonl"),
                "merchant-key",
                "audit-key",
                URI.create("http://localhost:" + merchant.getAddress().getPort() + "/notices"),
                SECRET,
                Duration.ofMillis(50)));
  }

  @AfterEach
  void stop() throws IOException {
    sim.close();
    merchant.stop(0);
  }

  @Test
  void oneKeyMovesMoneyOnce() throws Exception {
    String order = order("ok");

    List<Reply> replies = together(20, () -> post("/v1/payments", "key-1", order));

    assertThat(replies).extracting(r -> r.body().path("id").asString()).containsOnly(id(replies));
    assertThat(replies).filteredOn(r -> r.status() == 201).hasSize(1);
    assertThat(types()).containsExactly("created", "captured");
  }

  @Test
  void keyBelongsToOneRequest() throws Exception {
    post("/v1/payments", "key-1", order("ok"));

    assertThat(post("/v1/payments", "key-1", order("ok")).status()).isEqualTo(422);
    assertThat(types()).containsExactly("created", "captured");
  }

  @ParameterizedTest
  @CsvSource({
    "ok, 201, captured, 5000",
    "repeats, 201, captured, 5000",
    "declined, 201, failed, 0",
    "underpays, 201, captured, 2500",
    "slow, 201, processing, 0",
    "silent, 201, processing, 0",
    "reorders, 201, processing, 0",
  })
  void cardDecidesWhatHappensFirst(String card, int status, String state, int captured)
      throws Exception {
    Reply reply = post("/v1/payments", "key-1", order(card));

    assertThat(reply.status()).isEqualTo(status);
    assertThat(reply.body().path("status").asString()).isEqualTo(state);
    assertThat(reply.body().path("capturedCents").asInt()).isEqualTo(captured);
  }

  @Test
  void repeatedRequestGetsTheOldAnswerAndNotTheNewState() throws Exception {
    String order = order("slow");
    String id = post("/v1/payments", "key-1", order).body().path("id").asString();

    awaitState(id, "captured");

    Reply repeated = post("/v1/payments", "key-1", order);
    assertThat(repeated.status()).isEqualTo(200);
    assertThat(repeated.body().path("status").asString()).isEqualTo("processing");
  }

  @Test
  void moneyIsTakenAlthoughTheAnswerIsAnError() throws Exception {
    String order = order("errors");

    assertThat(post("/v1/payments", "key-1", order).status()).isEqualTo(500);

    Reply repeated = post("/v1/payments", "key-1", order);
    assertThat(repeated.body().path("status").asString()).isEqualTo("captured");
    String id = repeated.body().path("id").asString();
    assertThat(refund(id, "back-1", 5000).status()).isEqualTo(500);
    assertThat(refund(id, "back-1", 5000).body().path("refundedCents").asInt()).isEqualTo(5000);
    assertThat(types()).containsExactly("created", "captured", "refunded");
  }

  @Test
  void moneyIsTakenAlthoughNoAnswerComes() throws Exception {
    String order = order("hangs");
    patience = Duration.ofSeconds(3);

    assertThatThrownBy(() -> post("/v1/payments", "key-1", order))
        .isInstanceOf(HttpTimeoutException.class);

    patience = Duration.ofSeconds(30);
    assertThat(post("/v1/payments", "key-1", order).body().path("status").asString())
        .isEqualTo("captured");
    assertThat(types()).containsExactly("created", "captured");
  }

  @Test
  void paymentIsFoundByTheMerchantsReference() throws Exception {
    String purchase = UUID.randomUUID().toString();
    String id =
        post("/v1/payments", "key-1", order("ok", purchase, Instant.now()))
            .body()
            .path("id")
            .asString();

    JsonNode found = get("/v1/payments?reference=" + purchase).body().path("payments");
    assertThat(found.path(0).path("id").asString()).isEqualTo(id);
    assertThat(get("/v1/payments?reference=unknown").body().path("payments").size()).isZero();
  }

  @Test
  void canceledPaymentIsNeverTaken() throws Exception {
    String id = post("/v1/payments", "key-1", order("slow")).body().path("id").asString();

    assertThat(cancel(id)).isEqualTo("canceled");
    Thread.sleep(2500);

    assertThat(types()).containsExactly("created", "canceled");
  }

  @Test
  void latePaymentIsTakenAfterTheDeadlineWhateverTheMerchantWants() throws Exception {
    Instant deadline = Instant.now().plusSeconds(1);
    String id =
        post("/v1/payments", "key-1", order("late", UUID.randomUUID().toString(), deadline))
            .body()
            .path("id")
            .asString();

    assertThat(cancel(id)).isEqualTo("processing");
    awaitState(id, "captured");

    assertThat(Instant.now()).isAfter(deadline);
    assertThat(cancel(id)).isEqualTo("captured");
  }

  @Test
  void noMoreIsGivenBackThanWasTaken() throws Exception {
    String id = post("/v1/payments", "key-1", order("ok")).body().path("id").asString();

    List<Reply> replies = together(10, () -> refund(id, UUID.randomUUID().toString(), 5000));

    assertThat(replies).filteredOn(r -> r.status() == 201).hasSize(1);
    assertThat(replies).filteredOn(r -> r.status() == 409).hasSize(9);
    assertThat(types()).containsExactly("created", "captured", "refunded");
  }

  @Test
  void restartForgetsNothing() throws Exception {
    String slow = order("slow");
    String id = post("/v1/payments", "key-1", slow).body().path("id").asString();
    String done = post("/v1/payments", "key-2", order("ok")).body().path("id").asString();
    refund(done, "back-1", 1000);
    JsonNode before = ledger();
    sim.close();
    Files.writeString(
        dir.resolve("ledger.jsonl"), "{\"seq\":5,\"type\":\"capt", StandardOpenOption.APPEND);

    open();

    JsonNode after = ledger();
    assertThat(after.path("ledger")).isEqualTo(before.path("ledger"));
    assertThat(after.path("entries")).isEqualTo(before.path("entries"));
    assertThat(post("/v1/payments", "key-1", slow).body().path("id").asString()).isEqualTo(id);
    assertThat(refund(done, "back-1", 1000).status()).isEqualTo(200);
    awaitState(id, "captured");
    assertThat(types()).containsExactly("created", "created", "captured", "refunded", "captured");
  }

  @Test
  void noticeIsSignedAndSentAgainUntilItIsTaken() throws Exception {
    merchantAnswers = 500;
    post("/v1/payments", "key-1", order("ok"));
    awaitNotices(2);
    merchantAnswers = 204;
    awaitNotices(3);
    Thread.sleep(500);

    assertThat(received).hasSizeBetween(3, 4);
    assertThat(received).extracting(Received::body).containsOnly(received.getFirst().body());
    String signature = received.getFirst().signature();
    long seconds = Long.parseLong(signature.substring(2, signature.indexOf(',')));
    assertThat(signature)
        .isEqualTo(Notices.sign(SECRET.getBytes(UTF_8), seconds, received.getFirst().body()));
    assertThat(Instant.ofEpochSecond(seconds)).isAfter(Instant.now().minusSeconds(30));
  }

  @ParameterizedTest
  @CsvSource({
    "ok, 1, payment.captured",
    "declined, 1, payment.failed",
    "repeats, 5, payment.captured",
    "underpays, 1, payment.captured",
    "silent, 0,",
    "reorders, 3, payment.captured payment.processing payment.failed",
  })
  void cardDecidesWhatIsSaid(String card, int count, String types) throws Exception {
    post("/v1/payments", "key-1", order(card));
    awaitNotices(count);
    Thread.sleep(count == 0 ? 2500 : 200);

    List<JsonNode> notices = received.stream().map(r -> json.readTree(r.body())).toList();
    assertThat(notices).hasSize(count);
    assertThat(notices).extracting(n -> n.path("id").asString()).doesNotContain("");
    assertThat(notices.stream().map(n -> n.path("type").asString()).distinct().toList())
        .containsExactly(types == null ? new String[0] : types.split(" "));
    long ids = notices.stream().map(n -> n.path("id").asString()).distinct().count();
    assertThat(ids).isEqualTo(card.equals("repeats") ? 1 : count);
  }

  @Test
  void everyDoorHasItsOwnKey() throws Exception {
    assertThat(send("GET", "/v1/ledger?after=0", "merchant-key", null, null).status())
        .isEqualTo(401);
    assertThat(send("POST", "/v1/payments", "audit-key", "key-1", order("ok")).status())
        .isEqualTo(401);
    assertThat(send("GET", "/v1/payments?reference=x", null, null, null).status()).isEqualTo(401);
    assertThat(types()).isEmpty();
  }

  @Test
  void nonsenseIsRefused() throws Exception {
    assertThat(post("/v1/payments", "key-1", "{}").status()).isEqualTo(400);
    assertThat(post("/v1/payments", "key-1", "nonsense").status()).isEqualTo(400);
    assertThat(post("/v1/payments", null, order("ok")).status()).isEqualTo(400);
    assertThat(post("/v1/payments", "key-1", order("unknown")).status()).isEqualTo(400);
    assertThat(get("/v1/payments/pay_unknown").status()).isEqualTo(404);
    assertThat(types()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"reference", "amountCents", "currency", "card", "expiresAt"})
  void incompleteOrderIsRefusedBeforeItReachesTheLedger(String missing) throws Exception {
    ObjectNode order = (ObjectNode) json.readTree(order("late"));
    order.remove(missing);

    assertThat(post("/v1/payments", "key-1", order.toString()).status()).isEqualTo(400);
    assertThat(types()).isEmpty();

    sim.close();
    open();
    assertThat(post("/v1/payments", "key-1", order("ok")).status()).isEqualTo(201);
  }

  private String order(String card) {
    return order(card, UUID.randomUUID().toString(), Instant.now().plusSeconds(60));
  }

  private String order(String card, String purchase, Instant expiresAt) {
    return """
    {"reference": "%s", "event": 7, "amountCents": 5000, "currency": "EUR", "card": "%s",
     "expiresAt": "%s"}
    """
        .formatted(purchase, card, expiresAt);
  }

  private static String id(List<Reply> replies) {
    return replies.getFirst().body().path("id").asString();
  }

  private List<Reply> together(int times, Callable<Reply> call) throws Exception {
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Reply> replies = new ArrayList<>();
      for (Future<Reply> reply : pool.invokeAll(Collections.nCopies(times, call))) {
        replies.add(reply.get());
      }
      return replies;
    }
  }

  private void awaitState(String id, String state) throws Exception {
    Instant end = Instant.now().plusSeconds(30);
    while (!get("/v1/payments/" + id).body().path("status").asString().equals(state)) {
      assertThat(Instant.now()).as("payment becomes " + state).isBefore(end);
      Thread.sleep(50);
    }
  }

  private void awaitNotices(int count) throws InterruptedException {
    Instant end = Instant.now().plusSeconds(30);
    while (received.size() < count) {
      assertThat(Instant.now()).as("notice " + count + " arrives").isBefore(end);
      Thread.sleep(20);
    }
  }

  private String cancel(String id) throws Exception {
    return post("/v1/payments/" + id + "/cancel", null, "").body().path("status").asString();
  }

  private Reply refund(String id, String key, int cents) throws Exception {
    return post("/v1/payments/" + id + "/refunds", key, "{\"amountCents\": " + cents + "}");
  }

  private JsonNode ledger() throws Exception {
    return send("GET", "/v1/ledger?after=0", "audit-key", null, null).body();
  }

  private List<String> types() throws Exception {
    return ledger().path("entries").valueStream().map(e -> e.path("type").asString()).toList();
  }

  private Reply get(String path) throws Exception {
    return send("GET", path, "merchant-key", null, null);
  }

  private Reply post(String path, String key, String body) throws Exception {
    return send("POST", path, "merchant-key", key, body);
  }

  private Reply send(String method, String path, String apiKey, String key, String body)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(sim.url().resolve(path))
            .timeout(patience)
            .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
    if (apiKey != null) {
      request.header("Authorization", "Bearer " + apiKey);
    }
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    HttpResponse<String> response = http.send(request.build(), BodyHandlers.ofString());
    return new Reply(response.statusCode(), json.readTree(response.body()));
  }
}
