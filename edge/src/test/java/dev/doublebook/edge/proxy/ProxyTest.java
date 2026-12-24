package dev.doublebook.edge.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.DockerClient;
import dev.doublebook.edge.EdgeTest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

class ProxyTest extends EdgeTest {

  private static final String TOKEN = "payload.signature";
  private static final String HOLDS = "/api/v1/events/1/holds";

  @Autowired JsonMapper json;

  @Test
  void requestAndAnswerPassWithListedHeadersOnly() throws Exception {
    CORE_ANSWERS.put(
        HOLDS,
        exchange -> {
          exchange.getResponseHeaders().set("Server-Timing", "look;dur=1.5");
          exchange.getResponseHeaders().set("X-Internal", "secret");
          json(201, "{\"holdId\":\"h\"}").to(exchange);
        });

    HttpResponse<String> answer =
        send(
            request(HOLDS)
                .header("Authorization", "Bearer " + TOKEN)
                .header("Idempotency-Key", "key-12345")
                .header("X-Forwarded-For", "10.0.0.1")
                .header("Accept", "text/html")
                .POST(BodyPublishers.ofString("{\"seats\":[1]}")));

    assertThat(answer.statusCode()).isEqualTo(201);
    assertThat(answer.body()).isEqualTo("{\"holdId\":\"h\"}");
    assertThat(answer.headers().firstValue("Server-Timing")).contains("look;dur=1.5");
    assertThat(answer.headers().firstValue("X-Internal")).isEmpty();
    assertThat(CORE_SAW).hasSize(1);
    assertThat(CORE_SAW.getFirst().headers())
        .containsEntry("Authorization", List.of("Bearer " + TOKEN))
        .containsEntry("Idempotency-key", List.of("key-12345"))
        .doesNotContainKeys("X-forwarded-for", "Accept");
  }

  @Test
  void wireLogHasEveryAttemptAndNoToken() throws Exception {
    String key = UUID.randomUUID().toString();
    CORE_ANSWERS.put(
        "/api/v1/sessions", json(201, "{\"buyerId\":\"b-1\",\"token\":\"" + TOKEN + "\"}"));
    CORE_ANSWERS.put(HOLDS, json(409, "{\"code\":\"SEATS_TAKEN\"}"));

    HttpResponse<String> session = send(request("/api/v1/sessions").POST(BodyPublishers.noBody()));
    send(
        request(HOLDS)
            .header("Authorization", "Bearer " + TOKEN)
            .header("Idempotency-Key", key)
            .POST(BodyPublishers.ofString("{\"seats\":[1]}")));
    send(request("/api/v1/events").GET());

    List<Attempt> log = read(key);
    Attempt hold = log.getLast();
    Attempt created = log.get((int) (hold.seq() - log.getFirst().seq()) - 1);
    assertThat(session.body()).as("the visitor still gets the token").contains(TOKEN);
    assertThat(log).extracting(Attempt::toString).noneMatch(line -> line.contains(TOKEN));
    assertThat(log).extracting(Attempt::method).doesNotContain("GET");
    assertThat(created.answer()).isEqualTo("{\"buyerId\":\"b-1\"}");
    assertThat(hold.session()).as("same session, same hash").isEqualTo(created.session());
    assertThat(hold.request()).isEqualTo("{\"seats\":[1]}");
    assertThat(hold.status()).isEqualTo(409);
    assertThat(hold.seq()).isEqualTo(created.seq() + 1);
  }

  @Test
  void whatABuyerIsToldAboutAPurchaseIsEvidenceToo() throws Exception {
    String key = UUID.randomUUID().toString();
    CORE_ANSWERS.put("/api/v1/purchases/p-1", json(200, "{\"status\":\"PAID\"}"));

    send(
        request("/api/v1/purchases/p-1")
            .header("Authorization", "Bearer " + TOKEN)
            .header("Idempotency-Key", key));

    assertThat(read(key).getLast())
        .extracting(Attempt::method, Attempt::status, Attempt::answer)
        .containsExactly("GET", 200, "{\"status\":\"PAID\"}");
  }

  @Test
  void noticeOfTheProviderKeepsItsSignature() throws Exception {
    CORE_ANSWERS.put("/api/v1/webhooks/payments", json(204, ""));

    send(
        request("/api/v1/webhooks/payments")
            .header("Payment-Signature", "t=1,v1=abc")
            .POST(BodyPublishers.ofString("{\"id\":\"evt_1\"}")));

    assertThat(CORE_SAW.getFirst().headers())
        .containsEntry("Payment-signature", List.of("t=1,v1=abc"));
  }

  @Test
  void missingAnswerIsLoggedAndTheVisitorIsToldToRepeat() throws Exception {
    String key = UUID.randomUUID().toString();
    CORE_ANSWERS.put(HOLDS, exchange -> exchange.close());

    HttpResponse<String> answer =
        send(
            request(HOLDS)
                .header("Idempotency-Key", key)
                .POST(BodyPublishers.ofString("{\"seats\":[1]}")));

    assertThat(answer.statusCode()).isEqualTo(502);
    assertThat(answer.body()).contains("NO_ANSWER").contains("same Idempotency-Key");
    assertThat(read(key).getLast().status()).isZero();
  }

  @Test
  void visitorIsToldWhenToComeBack() throws Exception {
    CORE_ANSWERS.put(
        HOLDS,
        exchange -> {
          exchange.getResponseHeaders().set("Retry-After", "1");
          json(503, "{\"code\":\"UNAVAILABLE\"}").to(exchange);
        });

    HttpResponse<String> answer = send(request(HOLDS).POST(BodyPublishers.ofString("{}")));

    assertThat(answer.statusCode()).isEqualTo(503);
    assertThat(answer.headers().firstValue("Retry-After")).contains("1");
  }

  /** The core has more addresses than the public ones, its health report for example. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/v1/../../actuator/health",
        "/api/v1/%2e%2e/%2e%2e/actuator/health",
        "/api/v1/events/..;/..;/actuator/health",
        "/%61pi/v1/events",
        "/api/v1//events",
        "/api/v1/events;a=b"
      })
  void onlyPlainPathsReachTheCore(String path) throws Exception {
    HttpResponse<String> answer = send(request(path));

    assertThat(answer.statusCode()).isBetween(400, 499);
    assertThat(CORE_SAW).isEmpty();
  }

  @Test
  void methodThatNobodyTakesIsRefusedLikeEverythingElse() throws Exception {
    HttpResponse<String> answer =
        send(request("/api/v1/events").PUT(BodyPublishers.ofString("{}")));

    assertThat(answer.statusCode()).isEqualTo(405);
    assertThat(answer.headers().firstValue("Content-Type")).contains("application/problem+json");
    assertThat(answer.headers().firstValue("Allow").orElseThrow()).contains("GET", "POST");
    assertThat(CORE_SAW).isEmpty();
    assertThat(answer.body()).contains("METHOD_NOT_ALLOWED");
  }

  private enum Outage {
    FROZEN,
    RESTARTED
  }

  @ParameterizedTest
  @EnumSource
  void outageOfTheBrokerDelaysTheLogAndNotTheVisitor(Outage outage) throws Exception {
    DockerClient docker = KAFKA.getDockerClient();
    String broker = KAFKA.getContainerId();
    CORE_ANSWERS.put(HOLDS, json(201, "{\"holdId\":\"h\"}"));
    List<String> keys = Stream.generate(() -> UUID.randomUUID().toString()).limit(20).toList();

    switch (outage) {
      case FROZEN -> docker.pauseContainerCmd(broker).exec();
      case RESTARTED -> docker.stopContainerCmd(broker).exec();
    }
    try {
      for (String key : keys) {
        long start = System.nanoTime();
        HttpResponse<String> answer =
            send(
                request(HOLDS)
                    .header("Idempotency-Key", key)
                    .POST(BodyPublishers.ofString("{\"seats\":[1]}")));
        assertThat(answer.statusCode()).isEqualTo(201);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        Thread.sleep(100);
      }
    } finally {
      switch (outage) {
        case FROZEN -> docker.unpauseContainerCmd(broker).exec();
        case RESTARTED -> docker.startContainerCmd(broker).exec();
      }
    }

    assertThat(
            new WireLogReader(KAFKA.getBootstrapServers(), json)
                .attemptsUntil(all -> all.stream().map(Attempt::key).toList().containsAll(keys)))
        .extracting(Attempt::key)
        .containsAll(keys);
  }

  /** The core could read these bodies, and the wire log would keep only garbage of them. */
  @Test
  void bodyThatTheLogCannotKeepNeverReachesTheCore() throws Exception {
    byte[] utf16 = "{\"seats\":[1]}".getBytes(StandardCharsets.UTF_16LE);
    byte[] notText = {'{', (byte) 0xC3, '}'};

    for (byte[] body : List.of(utf16, notText)) {
      HttpResponse<String> answer = send(request(HOLDS).POST(BodyPublishers.ofByteArray(body)));

      assertThat(answer.statusCode()).isEqualTo(400);
      assertThat(answer.body()).contains("NOT_TEXT");
    }
    assertThat(CORE_SAW).isEmpty();
  }

  @Test
  void visitorCannotChooseTheEncodingInWhichTheCoreReads() throws Exception {
    send(
        request(HOLDS)
            .header("Content-Type", "application/json;charset=IBM037")
            .POST(BodyPublishers.ofString("{\"seats\":[1]}")));

    assertThat(CORE_SAW.getFirst().headers())
        .containsEntry("Content-type", List.of("application/json"));
  }

  @Test
  void largeBodyNeverReachesTheCore() throws Exception {
    HttpResponse<String> answer =
        send(request(HOLDS).POST(BodyPublishers.ofString("x".repeat(4097))));

    assertThat(answer.statusCode()).isEqualTo(413);
    assertThat(CORE_SAW).isEmpty();
  }

  /** Everything in the log up to the attempt with this key, in the order of its numbers. */
  private List<Attempt> read(String key) {
    List<Attempt> found =
        new WireLogReader(KAFKA.getBootstrapServers(), json)
            .attemptsUntil(attempts -> attempts.stream().anyMatch(a -> key.equals(a.key())));
    Attempt last = found.stream().filter(a -> key.equals(a.key())).findFirst().orElseThrow();
    return found.stream()
        .filter(a -> a.edge().equals(last.edge()) && a.seq() <= last.seq())
        .sorted(Comparator.comparingLong(Attempt::seq))
        .toList();
  }
}
