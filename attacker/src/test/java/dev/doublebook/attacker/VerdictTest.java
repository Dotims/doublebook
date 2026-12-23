package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The kit against a stub auditor that completes 1 more check with every status request. */
class VerdictTest {

  private static final Duration PATIENCE = Duration.ofMillis(1500);

  private final AtomicInteger checks = new AtomicInteger();
  private HttpServer server;
  private Api api;

  private int status = 200;
  private String startedAt = "first";
  private int violations = 3;
  private int events = 10;
  private boolean blind;
  private double lag;

  @BeforeEach
  void startStub() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    server.createContext(
        "/api/v1/audit/status",
        exchange -> {
          byte[] body =
              """
              {"startedAt": "%s", "checksRun": %d, "eventsChecked": %d, "violations": %d,
               "blind": %s, "feedLagSeconds": %s, "secondsSinceLastCheck": 0.01}
              """
                  .formatted(startedAt, checks.incrementAndGet(), events, violations, blind, lag)
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    server.start();
    URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    api = new Api(base, base);
  }

  @AfterEach
  void stopStub() {
    server.stop(0);
  }

  @Test
  void countsOnlyWhatIsNewSinceTheAttackBegan() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    violations += 2;
    events += 86;

    Verdict verdict = Verdict.await(api, before, PATIENCE);

    assertThat(verdict.given()).isTrue();
    assertThat(verdict.newViolations()).isEqualTo(2);
    assertThat(verdict.eventsChecked()).isEqualTo(86);
  }

  @Test
  void noVerdictWhileEventsOfTheAttackAreUnread() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    lag = 5;

    assertThat(Verdict.await(api, before, PATIENCE).obstacle()).contains("not read every event");
  }

  @Test
  void unreadEventsYoungerThanTheAttackDoNotDelayTheVerdict() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    lag = 0.05;

    assertThat(Verdict.await(api, before, PATIENCE).given()).isTrue();
  }

  @Test
  void noVerdictFromABlindAuditor() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    blind = true;

    assertThat(Verdict.await(api, before, PATIENCE).obstacle()).contains("blind");
  }

  @Test
  void noVerdictWhenTheAuditorRestartedDuringTheAttack() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    startedAt = "second";

    assertThat(Verdict.await(api, before, PATIENCE).obstacle()).contains("restarted");
  }

  @Test
  void noVerdictWhenTheAuditorCannotBeReached() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    status = 500;

    assertThat(Verdict.await(api, before, PATIENCE).given()).isFalse();
  }

  @Test
  void noVerdictWithoutTheTotalsFromBeforeTheAttack() throws Exception {
    status = 500;
    Verdict.Before before = Verdict.Before.read(api);
    status = 200;

    assertThat(Verdict.await(api, before, PATIENCE).given()).isFalse();
  }
}
