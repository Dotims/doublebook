package dev.doublebook.attacker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Thin HTTP client for the public API. Every call returns the status and the parsed body. */
final class Api {

  /**
   * The core's Server-Timing header.
   *
   * @param start when the core picked the request up, by its own clock. Null if it did not say
   * @param phases where it spent the time, in milliseconds
   */
  record Timing(Instant start, Map<String, Double> phases) {
    static final Timing UNKNOWN = new Timing(null, Map.of());
  }

  record Reply(int status, JsonNode body, Timing timing) {
    boolean ok() {
      return status >= 200 && status < 300;
    }

    String code() {
      return body.path("code").asString("");
    }

    String purchaseId() {
      return body.path("purchaseId").asString("none");
    }

    /** PENDING, PAID, FAILED, REFUND_PENDING or REFUNDED. */
    String purchaseStatus() {
      return body.path("status").asString("none");
    }

    boolean isPaid() {
      return ok() && purchaseStatus().equals("PAID");
    }

    boolean isOpen() {
      return ok() && purchaseStatus().endsWith("PENDING");
    }

    /** How long the list in this answer is, or UNKNOWN. */
    int count() {
      return ok() && body.isArray() ? body.size() : UNKNOWN;
    }

    /** How many notices of the provider the sale has received about this purchase. */
    int notices() {
      int count = 0;
      for (JsonNode step : body.path("history")) {
        if (step.path("what").asString("").startsWith("NOTICE_")) {
          count += step.path("times").asInt();
        }
      }
      return count;
    }
  }

  /** The sale did not say how many there are, which never counts as "none". */
  static final int UNKNOWN = -1;

  record Session(String buyerId, String token) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final URI target;
  private final String attackKey;
  private final Duration patience;
  private final AtomicLong attempts = new AtomicLong();
  private final AtomicLong failures = new AtomicLong();
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(5))
          .executor(Executors.newVirtualThreadPerTaskExecutor())
          .build();

  Api(URI target) {
    this(target, null, Duration.ofSeconds(30));
  }

  /**
   * @param attackKey lets this kit pass the request limit of its own instance
   * @param patience how long to wait for the end of a purchase
   */
  Api(URI target, String attackKey, Duration patience) {
    this.target = target;
    this.attackKey = attackKey;
    this.patience = patience;
  }

  /** Requests to hold, buy or give back a seat. The auditor counts the same ones. */
  long attempts() {
    return attempts.get();
  }

  /** Requests that got no answer or a 5xx: neither a success nor a refusal. */
  long failures() {
    return failures.get();
  }

  Session session() {
    JsonNode body = newSession().body();
    return new Session(body.path("buyerId").asString(), body.path("token").asString());
  }

  Reply newSession() {
    return send("POST", "/api/v1/sessions", Map.of(), "");
  }

  long arena(int seats, int holdTtlSeconds) {
    String json = "{\"seats\": %d, \"holdTtlSeconds\": %d}".formatted(seats, holdTtlSeconds);
    return send("POST", "/api/v1/arena/events", Map.of(), json).body().path("id").asLong();
  }

  Reply hold(String token, long eventId, List<Integer> seats, String key) {
    attempts.incrementAndGet();
    String json = "{\"seats\": " + seats + "}";
    return send("POST", "/api/v1/events/" + eventId + "/holds", as(token, key), json);
  }

  /** The answer may be a purchase that is still pending. */
  Reply checkout(String token, String holdId, String card, String key) {
    attempts.incrementAndGet();
    String json = "{\"card\": \"" + card + "\"}";
    return send("POST", "/api/v1/holds/" + holdId + "/checkout", as(token, key), json);
  }

  Reply release(String token, String holdId) {
    attempts.incrementAndGet();
    return send("DELETE", "/api/v1/holds/" + holdId, as(token), null);
  }

  Reply purchase(String token, String purchaseId) {
    return send("GET", "/api/v1/purchases/" + purchaseId, as(token), null);
  }

  /** Checks out and waits for the end of the purchase. A refusal comes back at once. */
  Reply buy(String token, String holdId, String card, String key) {
    return await(token, checkout(token, holdId, card, key));
  }

  /** Asks about a purchase until the money has settled or the patience is over. */
  Reply await(String token, Reply purchase) {
    Reply last = purchase;
    long giveUp = System.nanoTime() + patience.toNanos();
    while (last.isOpen() && System.nanoTime() < giveUp) {
      pause(100);
      last = purchase(token, purchase.purchaseId());
    }
    return last;
  }

  /** Something that only the payment provider may send. */
  Reply notice(String signature, String json) {
    Map<String, String> headers =
        signature == null ? Map.of() : Map.of("Payment-Signature", signature);
    return send("POST", "/api/v1/webhooks/payments", headers, json);
  }

  /** Sends a request and closes the connection, most of the time before the answer is there. */
  void hangUp(Supplier<Reply> request) throws InterruptedException {
    Thread caller =
        Thread.ofVirtual()
            .start(() -> {
              try {
                request.get();
              } catch (IllegalStateException e) {
                // Interrupted below.
              }
            });
    caller.join(Duration.ofMillis(ThreadLocalRandom.current().nextInt(1, 15)));
    caller.interrupt();
    caller.join();
  }

  Reply sales() {
    return send("GET", "/api/v1/events", Map.of(), null);
  }

  Reply seats(long eventId) {
    return send("GET", "/api/v1/events/" + eventId + "/seats", Map.of(), null);
  }

  Reply tickets(String token) {
    return send("GET", "/api/v1/tickets", as(token), null);
  }

  Reply auditStatus() {
    return send("GET", "/api/v1/audit/status", Map.of(), null);
  }

  Reply auditViolations() {
    return send("GET", "/api/v1/audit/violations", Map.of(), null);
  }

  static String key() {
    return UUID.randomUUID().toString();
  }

  private static Map<String, String> as(String token) {
    return Map.of("Authorization", "Bearer " + token);
  }

  private static Map<String, String> as(String token, String key) {
    return Map.of("Authorization", "Bearer " + token, "Idempotency-Key", key);
  }

  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private Reply send(String method, String path, Map<String, String> headers, String json) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(target.resolve(path)).timeout(Duration.ofSeconds(30));
    headers.forEach(request::header);
    if (attackKey != null && !attackKey.isBlank()) {
      request.header("X-Attack-Key", attackKey);
    }
    if (json != null && !json.isEmpty()) {
      request.header("Content-Type", "application/json");
    }
    request.method(
        method,
        json == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(json));
    try {
      HttpResponse<String> response =
          http.send(request.build(), HttpResponse.BodyHandlers.ofString());
      String text = response.body();
      JsonNode body =
          text == null || text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text);
      if (response.statusCode() >= 500) {
        failures.incrementAndGet();
      }
      return new Reply(response.statusCode(), body, timing(response));
    } catch (IOException e) {
      failures.incrementAndGet();
      return new Reply(0, JSON.createObjectNode().put("code", "IO_ERROR"), Timing.UNKNOWN);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static Timing timing(HttpResponse<String> response) {
    Instant start = null;
    Map<String, Double> phases = new LinkedHashMap<>();
    for (String metric : response.headers().firstValue("Server-Timing").orElse("").split(", ")) {
      int duration = metric.indexOf(";dur=");
      if (duration > 0) {
        phases.put(
            metric.substring(0, duration), Double.parseDouble(metric.substring(duration + 5)));
      } else if (metric.startsWith("start;desc=")) {
        start = Instant.parse(metric.substring("start;desc=".length()).replace("\"", ""));
      }
    }
    return new Timing(start, phases);
  }
}
