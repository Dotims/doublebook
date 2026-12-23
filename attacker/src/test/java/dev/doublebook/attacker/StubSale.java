package dev.doublebook.attacker;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** A sale that answers what a test tells it to, to check what the kit makes of the answers. */
final class StubSale implements AutoCloseable {

  /**
   * @param visitor 1 for the first session that was handed out, 2 for the next one
   */
  record Request(String path, int visitor, String body) {}

  record Answer(int status, String json) {}

  static final Answer NOTHING = new Answer(500, "{\"code\": \"INTERNAL\"}");

  private final AtomicInteger sessions = new AtomicInteger();
  private final HttpServer server;

  StubSale() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    on("/api/v1/arena/events", new Answer(201, "{\"id\": 1}"));
    on(
        "/api/v1/sessions",
        request ->
            new Answer(
                201,
                "{\"buyerId\": \"b\", \"token\": \"%d.s\"}".formatted(sessions.incrementAndGet())));
    server.start();
  }

  void on(String path, Answer always) {
    on(path, request -> always);
  }

  void on(String path, Function<Request, Answer> sale) {
    server.createContext(
        path,
        exchange -> {
          String token = exchange.getRequestHeaders().getFirst("Authorization");
          String visitor = token == null ? "0" : token.replaceAll("Bearer |\\.s", "");
          Answer answer =
              sale.apply(
                  new Request(
                      exchange.getRequestURI().getPath(),
                      visitor.matches("\\d+") ? Integer.parseInt(visitor) : 0,
                      new String(
                          exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
          byte[] body = answer.json().getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
  }

  Api api() {
    URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    return new Api(base, null, Duration.ofMillis(300));
  }

  @Override
  public void close() {
    server.stop(0);
  }

  static Answer hold(String id) {
    return new Answer(201, "{\"holdId\": \"%s\"}".formatted(id));
  }

  static Answer refused(String code) {
    return new Answer(409, "{\"code\": \"%s\"}".formatted(code));
  }

  static Answer purchase(String id, String status, Integer... seats) {
    StringBuilder tickets = new StringBuilder();
    for (int seat : seats) {
      tickets.append(tickets.isEmpty() ? "" : ",").append("{\"seatNo\": ").append(seat).append("}");
    }
    return new Answer(
        201,
        """
        {"purchaseId": "%s", "status": "%s", "amountCents": 5000, "tickets": [%s],
         "history": [{"what": "NOTICE_CAPTURED", "times": 5}]}
        """
            .formatted(id, status, tickets));
  }

  static Answer tickets(int count) {
    return new Answer(200, "[" + "{},".repeat(Math.max(0, count - 1)) + (count > 0 ? "{}]" : "]"));
  }
}
