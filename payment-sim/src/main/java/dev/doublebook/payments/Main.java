package dev.doublebook.payments;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

public final class Main {

  private Main() {}

  public static void main(String[] args) throws IOException {
    PaymentSim sim =
        PaymentSim.start(
            new PaymentSim.Settings(
                18083,
                Path.of(required("PAYMENTS_LEDGER")),
                required("PAYMENTS_KEY"),
                required("PAYMENTS_AUDIT_KEY"),
                URI.create(required("PAYMENTS_WEBHOOK_URL")),
                required("PAYMENTS_WEBHOOK_SECRET"),
                Duration.ofSeconds(1)));
    System.out.println("listening on " + sim.port());
  }

  private static String required(String name) {
    String value = System.getenv(name);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(name + " is not set");
    }
    return value;
  }
}
