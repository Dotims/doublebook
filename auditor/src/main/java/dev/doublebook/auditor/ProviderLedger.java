package dev.doublebook.auditor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Asks the payment provider for its own record, with a key that can do nothing else. */
final class ProviderLedger {

  /**
   * @param type "captured" or "refunded" when money has moved
   * @param purchaseId null if the provider was given a reference that is no purchase
   */
  record Entry(
      long seq,
      Instant at,
      String type,
      String payment,
      UUID purchaseId,
      long eventId,
      long cents,
      String currency) {}

  /**
   * @param ledger changes if the provider begins a new one
   * @param last the number of its last entry, whether it is on this page or not
   */
  record Page(String ledger, long last, List<Entry> entries) {}

  private static final Duration TIMEOUT = Duration.ofSeconds(2);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final String url;
  private final String key;

  ProviderLedger(String url, String key) {
    this.url = url;
    this.key = key;
  }

  Page after(long seq) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(url + "/v1/ledger?after=" + seq))
            .header("Authorization", "Bearer " + key)
            .timeout(TIMEOUT)
            .build();
    try {
      HttpResponse<byte[]> answer = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
      if (answer.statusCode() != 200) {
        throw new IllegalStateException("The provider answered " + answer.statusCode());
      }
      return page(JSON.readTree(answer.body()), seq);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static Page page(JsonNode page, long after) {
    List<Entry> entries = new ArrayList<>();
    for (JsonNode entry : page.required("entries")) {
      long seq = entry.required("seq").longValue();
      if (seq != after + entries.size() + 1) {
        throw new IllegalStateException("The ledger goes on with entry " + seq);
      }
      entries.add(
          new Entry(
              seq,
              Instant.parse(entry.required("at").stringValue()),
              entry.required("type").stringValue(),
              entry.required("payment").stringValue(),
              uuid(entry.required("reference").stringValue()),
              entry.required("event").longValue(),
              entry.required("amountCents").longValue(),
              entry.required("currency").stringValue()));
    }
    return new Page(
        page.required("ledger").stringValue(), page.required("last").longValue(), entries);
  }

  private static UUID uuid(String text) {
    try {
      return UUID.fromString(text);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
