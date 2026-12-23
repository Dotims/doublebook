package dev.doublebook.core.payment;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Talks to the provider. Never call this while a transaction is open. */
@Component
class ProviderClient {

  /** Nobody knows what has happened. Money may have moved. */
  static final class NoAnswer extends Exception {
    private final int status;

    private NoAnswer(int status, String message, Throwable cause) {
      super(message, cause);
      this.status = status;
    }

    /** What the buyer reads about it. */
    String step() {
      return status == 0 ? "NO_ANSWER" : "ANSWER_ERROR";
    }
  }

  static final String CURRENCY = "EUR";

  private final PaymentProperties properties;
  private final JsonMapper json;
  private final HttpClient http;

  ProviderClient(PaymentProperties properties, JsonMapper json) {
    this.properties = properties;
    this.json = json;
    this.http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(properties.timeout())
            .executor(Executors.newVirtualThreadPerTaskExecutor())
            .build();
  }

  /**
   * The purchase is the key, so repeating this moves no more money. The answer to a repeated
   * request is the old one and may be out of date.
   */
  Facts create(UUID purchase, long event, int cents, String card, OffsetDateTime deadline)
      throws NoAnswer {
    Map<String, Object> order =
        Map.of(
            "reference", purchase,
            "event", event,
            "amountCents", cents,
            "currency", CURRENCY,
            "card", card,
            "expiresAt", deadline.toInstant());
    try {
      return facts(send("POST", "/v1/payments", purchase.toString(), order));
    } catch (NoAnswer e) {
      if (e.status == 400) {
        return Facts.REFUSED;
      }
      throw e;
    }
  }

  Facts read(String id) throws NoAnswer {
    return facts(send("GET", "/v1/payments/" + id, null, null));
  }

  Optional<Facts> find(UUID purchase) throws NoAnswer {
    JsonNode found = send("GET", "/v1/payments?reference=" + purchase, null, null);
    return found.path("payments").isEmpty()
        ? Optional.empty()
        : Optional.of(facts(found.path("payments").path(0)));
  }

  /** The provider decides: the answer says whether the money had been taken already. */
  Facts cancel(String id) throws NoAnswer {
    return facts(send("POST", "/v1/payments/" + id + "/cancel", null, null));
  }

  /** What has been given back before is part of the key, so a lost answer cannot pay twice. */
  Facts refund(String id, UUID purchase, int refundedBefore, int cents) throws NoAnswer {
    return facts(
        send(
            "POST",
            "/v1/payments/" + id + "/refunds",
            purchase + "-refund-" + refundedBefore,
            Map.of("amountCents", cents)));
  }

  private static Facts facts(JsonNode payment) {
    return new Facts(
        payment.required("id").stringValue(),
        Facts.State.valueOf(payment.required("status").stringValue().toUpperCase(Locale.ROOT)),
        payment.required("capturedCents").intValue(),
        payment.required("refundedCents").intValue(),
        payment.required("currency").stringValue());
  }

  private JsonNode send(String method, String path, String key, Object body) throws NoAnswer {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(properties.providerUrl().resolve(path))
            .timeout(properties.timeout())
            .header("Authorization", "Bearer " + properties.providerKey())
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? BodyPublishers.noBody()
                    : BodyPublishers.ofString(json.writeValueAsString(body)));
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    try {
      HttpResponse<String> answer = http.send(request.build(), BodyHandlers.ofString());
      if (answer.statusCode() >= 300) {
        throw new NoAnswer(
            answer.statusCode(), "The provider answered " + answer.statusCode(), null);
      }
      return json.readTree(answer.body());
    } catch (IOException | JacksonException e) {
      throw new NoAnswer(0, e.toString(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NoAnswer(0, "Interrupted", e);
    }
  }
}
