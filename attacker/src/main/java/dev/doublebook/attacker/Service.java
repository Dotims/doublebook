package dev.doublebook.attacker;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import tools.jackson.databind.json.JsonMapper;

/** Runs a race whenever a visitor asks for one and streams it back, one JSON object per line. */
final class Service {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int MAX_BUYERS = 500;
  private static final String STEPS = "application/x-ndjson";

  private final Api api;
  private final Bot bot;
  private final Semaphore lanes = new Semaphore(2);
  private final HttpServer server;
  private volatile byte[] lastRace = {};

  Service(Api api, Bot bot, int port) throws IOException {
    this.api = api;
    this.bot = bot;
    this.server = HttpServer.create(new InetSocketAddress(port), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/api/v1/attacks/race-one-seat", this::race);
    server.createContext("/api/v1/attacks/last-race", this::lastRace);
    server.createContext("/api/v1/attacks", exchange -> answer(exchange, 200, bot.report()));
    server.createContext("/health", exchange -> answer(exchange, 200, Map.of("status", "UP")));
  }

  int start() {
    server.start();
    return server.getAddress().getPort();
  }

  void stop() {
    server.stop(0);
  }

  /** The first visitor should find a real race to look at, not an empty page. */
  void raceOnce(int buyers) throws InterruptedException {
    while (lastRace.length == 0) {
      run(buyers, OutputStream.nullOutputStream());
      Thread.sleep(lastRace.length == 0 ? 2000 : 0);
    }
  }

  private void lastRace(HttpExchange exchange) throws IOException {
    byte[] steps = lastRace;
    if (steps.length == 0) {
      problem(exchange, 404, "Not Found", "NO_RACE_YET", "Nobody has raced since the start");
    } else {
      answer(exchange, 200, STEPS, steps);
    }
  }

  private void race(HttpExchange exchange) throws IOException {
    if (!exchange.getRequestMethod().equals("POST")) {
      problem(exchange, 405, "Method Not Allowed", "METHOD_NOT_ALLOWED", "Start a race with POST");
      return;
    }
    int buyers;
    try {
      String body = new String(exchange.getRequestBody().readNBytes(200), UTF_8);
      buyers = JSON.readTree(body).path("buyers").asInt(0);
    } catch (RuntimeException e) {
      buyers = 0;
    }
    if (buyers < 2 || buyers > MAX_BUYERS) {
      problem(
          exchange,
          400,
          "Bad Request",
          "INVALID_REQUEST",
          "A race takes 2 to " + MAX_BUYERS + " buyers");
      return;
    }
    if (!lanes.tryAcquire()) {
      problem(
          exchange,
          429,
          "Too Many Requests",
          "ATTACKS_BUSY",
          "Other visitors are attacking. Try again in a moment");
      return;
    }
    try {
      exchange.getResponseHeaders().set("Content-Type", STEPS);
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.sendResponseHeaders(200, 0);
      try (OutputStream out = exchange.getResponseBody()) {
        run(buyers, out);
      }
    } finally {
      lanes.release();
    }
  }

  private void run(int buyers, OutputStream visitor) {
    ByteArrayOutputStream record = new ByteArrayOutputStream();
    try {
      new Race(api).run(buyers, (type, data) -> tell(record, visitor, type, data));
      lastRace = record.toByteArray();
    } catch (Exception e) {
      tell(record, visitor, "failed", Map.of("reason", "The race could not be finished"));
    }
  }

  /** Shots end at the same time on many threads. A visitor who has left does not stop the race. */
  private static void tell(
      ByteArrayOutputStream record, OutputStream visitor, String type, Object data) {
    byte[] line =
        (JSON.writeValueAsString(Map.of("type", type, "data", data)) + "\n").getBytes(UTF_8);
    synchronized (record) {
      record.writeBytes(line);
      try {
        visitor.write(line);
        visitor.flush();
      } catch (IOException e) {
        // Nobody is listening any more.
      }
    }
  }

  private static void problem(
      HttpExchange exchange, int status, String title, String code, String detail)
      throws IOException {
    byte[] problem =
        JSON.writeValueAsBytes(
            Map.of("title", title, "status", status, "detail", detail, "code", code));
    answer(exchange, status, "application/problem+json", problem);
  }

  private static void answer(HttpExchange exchange, int status, Object body) throws IOException {
    answer(exchange, status, "application/json", JSON.writeValueAsBytes(body));
  }

  private static void answer(HttpExchange exchange, int status, String type, byte[] bytes)
      throws IOException {
    exchange.getResponseHeaders().set("Content-Type", type);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
