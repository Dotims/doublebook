package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.doublebook.contract.Contract;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The console gets every step of a race, against a stub core with one seat. */
class ServiceTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final AtomicBoolean seatTaken = new AtomicBoolean();
  private final AtomicBoolean seatSold = new AtomicBoolean();
  private final AtomicInteger checks = new AtomicInteger();
  private HttpServer core;
  private Service service;
  private URI address;

  @BeforeEach
  void start() throws IOException {
    core = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    core.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    core.createContext(
        "/api/v1/sessions", e -> reply(e, 201, "{\"buyerId\":\"b\",\"token\":\"t.s\"}"));
    core.createContext("/api/v1/arena/events", e -> reply(e, 201, "{\"id\":7}"));
    core.createContext("/api/v1/events/7/holds", this::hold);
    core.createContext(
        "/api/v1/holds/h/checkout",
        e ->
            reply(
                e,
                seatSold.compareAndSet(false, true) ? 201 : 409,
                "{\"code\":\"HOLD_CHECKED_OUT\"}"));
    core.createContext(
        "/api/v1/events/7/seats", e -> reply(e, 200, "[{\"status\":\"SOLD\",\"version\":2}]"));
    core.createContext("/api/v1/tickets", e -> reply(e, 200, "[{\"ticketId\":\"k\"}]"));
    core.createContext(
        "/api/v1/audit/status",
        e ->
            reply(
                e,
                200,
                "{\"startedAt\":\"now\",\"violations\":0,\"eventsChecked\":2,\"checksRun\":"
                    + checks.incrementAndGet()
                    + "}"));
    core.start();
    URI base = URI.create("http://127.0.0.1:" + core.getAddress().getPort());
    Api api = new Api(base);
    service = new Service(api, new Bot(List.of(), 1), 0);
    address = URI.create("http://127.0.0.1:" + service.start());
  }

  @AfterEach
  void stop() {
    service.stop();
    core.stop(0);
  }

  @Test
  void raceIsToldStepByStep() throws Exception {
    HttpResponse<String> answer = race("{\"buyers\":20}");

    List<JsonNode> steps = answer.body().lines().map(JSON::readTree).toList();
    List<JsonNode> shots = ofType(steps, "shot");
    assertThat(answer.statusCode()).isEqualTo(200);
    assertThat(steps.getFirst().path("type").asString()).isEqualTo("start");
    assertThat(shots).hasSize(20);
    assertThat(shots).filteredOn(shot -> shot.path("status").asInt() == 201).hasSize(1);
    assertThat(shots)
        .filteredOn(shot -> shot.path("status").asInt() == 409)
        .hasSize(19)
        .allSatisfy(shot -> {
          assertThat(shot.path("refusedBy").asString()).isEqualTo("guard");
          assertThat(shot.path("phases").path("lock").asDouble()).isEqualTo(12.5);
          assertThat(shot.path("coreMs").asDouble())
              .isBetween(shot.path("startMs").asDouble() - 1, shot.path("endMs").asDouble() + 1);
        });
    assertThat(ofType(steps, "checkout")).hasSize(3);
    assertThat(ofType(steps, "seat").getFirst().path("tickets").asInt()).isEqualTo(1);
    assertThat(steps.getLast().path("type").asString()).isEqualTo("verdict");
    assertThat(steps.getLast().path("data").path("newViolations").asInt()).isZero();
  }

  @Test
  void ticketsThatCannotBeReadAreNotCounted() throws Exception {
    core.removeContext("/api/v1/tickets");
    core.createContext(
        "/api/v1/tickets",
        e -> reply(e, 502, "{\"status\":502,\"code\":\"NO_ANSWER\",\"detail\":\"Try again\"}"));

    List<JsonNode> steps = race("{\"buyers\":2}").body().lines().map(JSON::readTree).toList();

    assertThat(ofType(steps, "seat").getFirst().path("tickets").isNull()).isTrue();
  }

  @Test
  void lastRaceIsKeptForTheNextVisitor() throws Exception {
    assertThat(get("/api/v1/attacks/last-race").statusCode()).isEqualTo(404);

    HttpResponse<String> race = race("{\"buyers\":5}");

    assertThat(get("/api/v1/attacks/last-race").body()).isEqualTo(race.body());
  }

  @Test
  void raceWithTooManyBuyersIsRefused() throws Exception {
    assertThat(race("{\"buyers\":501}").statusCode()).isEqualTo(400);
    assertThat(race("{\"buyers\":").statusCode()).isEqualTo(400);
    assertThat(race("").statusCode()).isEqualTo(400);
  }

  private static List<JsonNode> ofType(List<JsonNode> steps, String type) {
    return steps.stream()
        .filter(step -> step.path("type").asString().equals(type))
        .map(step -> step.path("data"))
        .toList();
  }

  private HttpResponse<String> race(String body) throws Exception {
    return send("POST", "/api/v1/attacks/race-one-seat", body);
  }

  private HttpResponse<String> get(String path) throws Exception {
    return send("GET", path, "");
  }

  private HttpResponse<String> send(String method, String path, String body) throws Exception {
    HttpResponse<String> answer =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(address.resolve(path))
                    .method(method, HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    Contract.check(method, path, answer);
    if (answer.headers().firstValue("Content-Type").orElseThrow().equals("application/x-ndjson")) {
      answer.body().lines().forEach(step -> Contract.checkMessage("RaceStep", step));
    }
    return answer;
  }

  private void hold(HttpExchange exchange) throws IOException {
    exchange
        .getResponseHeaders()
        .set("Server-Timing", "start;desc=\"" + Instant.now() + "\", look;dur=1.0, lock;dur=12.5");
    if (seatTaken.compareAndSet(false, true)) {
      reply(exchange, 201, "{\"holdId\":\"h\"}");
    } else {
      reply(exchange, 409, "{\"code\":\"SEATS_TAKEN\",\"refusedBy\":\"guard\"}");
    }
  }

  private static void reply(HttpExchange exchange, int status, String json) throws IOException {
    exchange.getRequestBody().readAllBytes();
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
