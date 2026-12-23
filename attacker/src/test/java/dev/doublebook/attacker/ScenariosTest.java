package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the scenarios against a stub server, to check the verdict logic itself. */
class ScenariosTest {

  private static final String ERROR = "{\"code\": \"INTERNAL\"}";

  private HttpServer server;
  private Scenarios scenarios;

  @BeforeEach
  void startStub() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    server.createContext(
        "/api/v1/sessions",
        exchange -> reply(exchange, 201, "{\"buyerId\": \"b\", \"token\": \"t.s\"}"));
    server.createContext("/api/v1/arena/events", exchange -> reply(exchange, 201, "{\"id\": 1}"));
    server.start();
    URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    scenarios = new Scenarios(new Api(base, base));
  }

  @AfterEach
  void stopStub() {
    server.stop(0);
  }

  @Test
  void sweepDoesNotHoldWhenTheCoreSellsNothing() throws Exception {
    server.createContext("/api/v1/events/", exchange -> reply(exchange, 500, ERROR));

    assertThat(scenarios.sweep(4, 8).held()).isFalse();
  }

  @Test
  void sweepHoldsWhenEverySeatIsSoldOnce() throws Exception {
    Set<String> taken = ConcurrentHashMap.newKeySet();
    server.createContext(
        "/api/v1/events/",
        exchange -> {
          String seat =
              digits(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          if (taken.add(seat)) {
            reply(exchange, 201, "{\"holdId\": \"" + seat + "\"}");
          } else {
            reply(exchange, 409, "{\"code\": \"SEATS_TAKEN\"}");
          }
        });
    server.createContext(
        "/api/v1/holds/",
        exchange -> {
          String seat =
              digits(exchange.getRequestURI().getPath().substring("/api/v1/holds/".length()));
          reply(
              exchange,
              201,
              "{\"purchaseId\": \"p" + seat + "\", \"tickets\": [{\"seatNo\": " + seat + "}]}");
        });

    assertThat(scenarios.sweep(4, 8).held()).isTrue();
  }

  @Test
  void raceDoesNotHoldWhenLosersGetServerErrors() throws Exception {
    stubRace(500, ERROR);

    assertThat(scenarios.raceOneSeat(8).held()).isFalse();
  }

  @Test
  void raceHoldsWhenOneBuyerWinsAndTheRestAreTurnedAway() throws Exception {
    stubRace(409, "{\"code\": \"SEATS_TAKEN\"}");

    assertThat(scenarios.raceOneSeat(8).held()).isTrue();
  }

  private void stubRace(int loserStatus, String loserBody) {
    AtomicInteger holds = new AtomicInteger();
    AtomicInteger checkouts = new AtomicInteger();
    server.createContext(
        "/api/v1/events/",
        exchange -> {
          if (holds.incrementAndGet() == 1) {
            reply(exchange, 201, "{\"holdId\": \"h\"}");
          } else {
            reply(exchange, loserStatus, loserBody);
          }
        });
    server.createContext(
        "/api/v1/holds/",
        exchange -> {
          if (checkouts.incrementAndGet() == 1) {
            reply(exchange, 201, "{\"purchaseId\": \"p\"}");
          } else {
            reply(exchange, 409, "{\"code\": \"HOLD_CHECKED_OUT\"}");
          }
        });
  }

  private static String digits(String text) {
    return text.replaceAll("\\D", "");
  }

  private static void reply(HttpExchange exchange, int status, String json) throws IOException {
    exchange.getRequestBody().readAllBytes();
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }
}
