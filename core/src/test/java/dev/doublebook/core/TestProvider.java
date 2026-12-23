package dev.doublebook.core;

import dev.doublebook.payments.PaymentSim;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One payment provider per test JVM. */
public final class TestProvider {

  private static final PaymentSim SIM = start();

  private TestProvider() {}

  public static void sendNoticesTo(int corePort) {
    SIM.sendNoticesTo(URI.create("http://localhost:" + corePort + "/api/v1/webhooks/payments"));
  }

  public static URI url() {
    return SIM.url();
  }

  public static String key() {
    return SIM.settings().merchantKey();
  }

  public static String webhookSecret() {
    return SIM.settings().webhookSecret();
  }

  /** What the provider has written down about a purchase, in order. */
  public static List<JsonNode> ledgerOf(UUID purchase) throws IOException, InterruptedException {
    try (HttpClient http = HttpClient.newHttpClient()) {
      HttpRequest request =
          HttpRequest.newBuilder(SIM.url().resolve("/v1/ledger?after=0"))
              .header("Authorization", "Bearer " + SIM.settings().auditKey())
              .build();
      JsonNode page =
          JsonMapper.shared().readTree(http.send(request, BodyHandlers.ofString()).body());
      return page.path("entries")
          .valueStream()
          .filter(entry -> entry.path("reference").asString().equals(purchase.toString()))
          .toList();
    }
  }

  private static PaymentSim start() {
    try {
      return PaymentSim.temporary();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
