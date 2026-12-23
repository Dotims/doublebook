package dev.doublebook.payments;

import dev.doublebook.payments.Ledger.Type;
import dev.doublebook.payments.Payment.Status;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.json.JsonMapper;

/** Tells the merchant what has happened, more or less as a real provider does. */
class Notices {

  record Notice(String id, String type, Instant createdAt, Payment payment) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int TRIES = 5;
  private static final int REPEATS = 5;

  private volatile URI merchant;
  private final byte[] secret;
  private final Duration firstWait;
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(2))
          .executor(Executors.newVirtualThreadPerTaskExecutor())
          .build();

  /**
   * @param merchant where notices go, or null for nowhere
   * @param firstWait before a notice that nobody has taken is sent again. It doubles every time
   */
  Notices(URI merchant, String secret, Duration firstWait) {
    this.merchant = merchant;
    this.secret = secret.getBytes(StandardCharsets.UTF_8);
    this.firstWait = firstWait;
  }

  void sendTo(URI merchant) {
    this.merchant = merchant;
  }

  void about(Type type, Payment payment) {
    if (merchant == null || payment.card() == Card.SILENT) {
      return;
    }
    Notice notice = notice(type.name().toLowerCase(Locale.ROOT), payment, Instant.now());
    switch (payment.card()) {
      case REPEATS -> {
        for (int i = 0; i < REPEATS; i++) {
          send(List.of(notice));
        }
      }
      case REORDERS -> {
        Instant earlier = notice.createdAt().minusSeconds(2);
        send(
            List.of(
                notice,
                notice("processing", payment.withStatus(Status.PROCESSING), earlier),
                notice("failed", payment.withStatus(Status.FAILED), earlier.minusSeconds(5))));
      }
      default -> send(List.of(notice));
    }
  }

  private static Notice notice(String what, Payment payment, Instant at) {
    String id = "evt_" + UUID.randomUUID().toString().replace("-", "");
    return new Notice(id, "payment." + what, at, payment);
  }

  /** One after the other, each until it is taken or given up. */
  private void send(List<Notice> inOrder) {
    Thread.ofVirtual()
        .start(() -> {
          try {
            for (Notice notice : inOrder) {
              Duration wait = firstWait;
              for (int left = TRIES; left > 0 && !deliver(notice); left--) {
                Thread.sleep(wait);
                wait = wait.multipliedBy(2);
              }
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });
  }

  private boolean deliver(Notice notice) throws InterruptedException {
    String body = JSON.writeValueAsString(notice);
    HttpRequest request =
        HttpRequest.newBuilder(merchant)
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json")
            .header("Payment-Signature", sign(secret, Instant.now().getEpochSecond(), body))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    try {
      int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
      return status >= 200 && status < 300;
    } catch (IOException e) {
      return false;
    }
  }

  /** The time is part of what is signed, so an old notice cannot be sent again as a new one. */
  static String sign(byte[] secret, long seconds, String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      byte[] hash = mac.doFinal((seconds + "." + body).getBytes(StandardCharsets.UTF_8));
      return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(hash);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
