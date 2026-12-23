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
import java.util.concurrent.atomic.AtomicLong;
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
  }

  record Session(String buyerId, String token) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final URI target;
  private final String attackKey;
  private final AtomicLong failures = new AtomicLong();
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(5))
          .executor(Executors.newVirtualThreadPerTaskExecutor())
          .build();

  Api(URI target) {
    this(target, null);
  }

  /** The key lets this kit pass the request limit of its own instance. */
  Api(URI target, String attackKey) {
    this.target = target;
    this.attackKey = attackKey;
  }

  /** Requests that got no answer or a 5xx: neither a success nor a refusal. */
  long failures() {
    return failures.get();
  }

  Session session() {
    JsonNode body = send("POST", "/api/v1/sessions", null, null, "").body();
    return new Session(body.path("buyerId").asString(), body.path("token").asString());
  }

  long arena(int seats, int holdTtlSeconds) {
    String json = "{\"seats\": %d, \"holdTtlSeconds\": %d}".formatted(seats, holdTtlSeconds);
    return send("POST", "/api/v1/arena/events", null, null, json).body().path("id").asLong();
  }

  Reply hold(String token, long eventId, List<Integer> seats, String key) {
    return send(
        "POST", "/api/v1/events/" + eventId + "/holds", token, key, "{\"seats\": " + seats + "}");
  }

  Reply checkout(String token, String holdId, String key) {
    return send("POST", "/api/v1/holds/" + holdId + "/checkout", token, key, "");
  }

  Reply release(String token, String holdId) {
    return send("DELETE", "/api/v1/holds/" + holdId, token, null, null);
  }

  Reply sales() {
    return send("GET", "/api/v1/events", null, null, null);
  }

  Reply seats(long eventId) {
    return send("GET", "/api/v1/events/" + eventId + "/seats", null, null, null);
  }

  Reply tickets(String token) {
    return send("GET", "/api/v1/tickets", token, null, null);
  }

  Reply auditStatus() {
    return send("GET", "/api/v1/audit/status", null, null, null);
  }

  Reply auditViolations() {
    return send("GET", "/api/v1/audit/violations", null, null, null);
  }

  static String key() {
    return UUID.randomUUID().toString();
  }

  private Reply send(String method, String path, String token, String key, String json) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(target.resolve(path)).timeout(Duration.ofSeconds(30));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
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
