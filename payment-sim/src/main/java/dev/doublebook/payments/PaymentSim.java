package dev.doublebook.payments;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

/** A payment provider in one process. The tests of the sale start it like this as well. */
public final class PaymentSim implements AutoCloseable {

  /**
   * @param merchantKey what the sale has to show to move money
   * @param auditKey what the auditor has to show to read the ledger
   * @param webhookUrl where notices go, or null for nowhere
   */
  public record Settings(
      int port,
      Path ledger,
      String merchantKey,
      String auditKey,
      URI webhookUrl,
      String webhookSecret,
      Duration noticeRetry) {}

  private final Settings settings;
  private final Ledger ledger;
  private final Notices notices;
  private final Server server;
  private final int port;

  private PaymentSim(Settings settings, Ledger ledger, Notices notices, Server server) {
    this.settings = settings;
    this.ledger = ledger;
    this.notices = notices;
    this.server = server;
    this.port = server.start();
  }

  public static PaymentSim start(Settings settings) throws IOException {
    Ledger ledger = Ledger.open(settings.ledger());
    Notices notices =
        new Notices(settings.webhookUrl(), settings.webhookSecret(), settings.noticeRetry());
    Provider provider = new Provider(ledger, notices);
    return new PaymentSim(
        settings,
        ledger,
        notices,
        new Server(provider, ledger, settings.merchantKey(), settings.auditKey(), settings.port()));
  }

  /** For tests: random keys, a free port and a ledger that nobody needs afterwards. */
  public static PaymentSim temporary() throws IOException {
    Path ledger = Files.createTempFile("ledger", ".jsonl");
    ledger.toFile().deleteOnExit();
    return start(
        new Settings(
            0,
            ledger,
            UUID.randomUUID().toString(),
            UUID.randomUUID().toString(),
            null,
            UUID.randomUUID().toString(),
            Duration.ofMillis(200)));
  }

  public Settings settings() {
    return settings;
  }

  /** For a merchant whose address is not known before it has started. */
  public void sendNoticesTo(URI webhookUrl) {
    notices.sendTo(webhookUrl);
  }

  public int port() {
    return port;
  }

  public URI url() {
    return URI.create("http://localhost:" + port);
  }

  @Override
  public void close() throws IOException {
    server.stop();
    ledger.close();
  }
}
