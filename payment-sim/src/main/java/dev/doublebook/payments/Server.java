package dev.doublebook.payments;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import dev.doublebook.payments.Provider.Answer;
import dev.doublebook.payments.Provider.Order;
import dev.doublebook.payments.Provider.Refusal;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** The provider's API. It is shaped like that of a real one, so the sale needs no special case. */
final class Server {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PAYMENT = "/v1/payments/([a-z0-9_]+)";
  private static final Pattern READ = Pattern.compile("GET " + PAYMENT);
  private static final Pattern CANCEL = Pattern.compile("POST " + PAYMENT + "/cancel");
  private static final Pattern REFUND = Pattern.compile("POST " + PAYMENT + "/refunds");
  private static final int LEDGER_PAGE = 1000;

  /** Longer than any client waits. */
  private static final Duration HANGS = Duration.ofSeconds(60);

  private record RefundRequest(int amountCents) {}

  private final Provider provider;
  private final Ledger ledger;
  private final HttpServer server;

  Server(Provider provider, Ledger ledger, String merchantKey, String auditKey, int port)
      throws IOException {
    this.provider = provider;
    this.ledger = ledger;
    this.server = HttpServer.create(new InetSocketAddress(port), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/v1/payments", guarded(merchantKey, this::payments));
    server.createContext("/v1/ledger", guarded(auditKey, this::ledger));
    server.createContext("/health", exchange -> answer(exchange, 200, Map.of("status", "UP")));
  }

  int start() {
    server.start();
    return server.getAddress().getPort();
  }

  void stop() {
    server.stop(0);
  }

  private static HttpHandler guarded(String key, HttpHandler handler) {
    byte[] expected = ("Bearer " + key).getBytes(UTF_8);
    return exchange -> {
      String given = exchange.getRequestHeaders().getFirst("Authorization");
      try {
        if (given == null || !MessageDigest.isEqual(expected, given.getBytes(UTF_8))) {
          throw new Refusal(401, "UNAUTHORIZED", "The key is missing or wrong");
        }
        handler.handle(exchange);
      } catch (Refusal e) {
        answer(exchange, e.status, Map.of("code", e.code, "detail", e.getMessage()));
      } catch (JacksonException | IllegalArgumentException e) {
        answer(exchange, 400, Map.of("code", "INVALID_REQUEST", "detail", "Not a valid request"));
      }
    };
  }

  private void payments(HttpExchange exchange) throws IOException {
    String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
    Matcher read = READ.matcher(route);
    Matcher cancel = CANCEL.matcher(route);
    Matcher refund = REFUND.matcher(route);
    if (route.equals("POST /v1/payments")) {
      Order order = JSON.readValue(exchange.getRequestBody().readAllBytes(), Order.class);
      respond(exchange, provider.create(key(exchange), order));
    } else if (route.equals("GET /v1/payments")) {
      String query = String.valueOf(exchange.getRequestURI().getQuery());
      List<Payment> found = provider.byReference(query.replaceFirst("^reference=", ""));
      answer(exchange, 200, Map.of("payments", found));
    } else if (read.matches()) {
      answer(exchange, 200, provider.find(read.group(1)));
    } else if (cancel.matches()) {
      answer(exchange, 200, provider.cancel(cancel.group(1)));
    } else if (refund.matches()) {
      int cents =
          JSON.readValue(exchange.getRequestBody().readAllBytes(), RefundRequest.class)
              .amountCents();
      respond(exchange, provider.refund(key(exchange), refund.group(1), cents));
    } else {
      throw new Refusal(404, "NOT_FOUND", "No such address");
    }
  }

  private static String key(HttpExchange exchange) {
    String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
    if (key == null || key.isBlank()) {
      throw new Refusal(400, "KEY_MISSING", "Idempotency-Key is missing");
    }
    return key;
  }

  /** By now the money has moved. What the merchant hears about it depends on the card. */
  private static void respond(HttpExchange exchange, Answer answer) throws IOException {
    Card card = answer.payment().card();
    if (!answer.repeated() && card == Card.HANGS) {
      try {
        Thread.sleep(HANGS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      exchange.close();
    } else if (!answer.repeated() && card == Card.ERRORS) {
      answer(exchange, 500, Map.of("code", "INTERNAL_ERROR", "detail", "Something went wrong"));
    } else {
      answer(exchange, answer.repeated() ? 200 : 201, answer.payment());
    }
  }

  private void ledger(HttpExchange exchange) throws IOException {
    String query = String.valueOf(exchange.getRequestURI().getQuery());
    long after = Long.parseLong(query.replaceFirst("^after=", ""));
    answer(exchange, 200, ledger.after(after, LEDGER_PAGE));
  }

  private static void answer(HttpExchange exchange, int status, Object body) throws IOException {
    byte[] bytes = JSON.writeValueAsBytes(body);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
