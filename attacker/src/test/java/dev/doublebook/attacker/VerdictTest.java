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
  private boolean withRequestLog = true;
  private int requests = 100;
  private int missing = 1;
  private double requestLag;
  private double moneyLag;

  @BeforeEach
  void startStub() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    server.createContext(
        "/api/v1/audit/status",
        exchange -> {
          byte[] body =
              """
              {"startedAt": "%s", "checksRun": %d, "eventsChecked": %d, "violations": %d,
               "blind": %s, "feedLagSeconds": %s, "secondsSinceLastCheck": 0.01, "wire": %s,
               "money": {"lagSeconds": %s}}
              """
                  .formatted(
                      startedAt,
                      checks.incrementAndGet(),
                      events,
                      violations,
                      blind,
                      lag,
                      withRequestLog ? requestLog() : null,
                      moneyLag)
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });
    server.start();
    URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    api = new Api(base);
  }

  private String requestLog() {
    return """
    {"attempts": %d, "missing": %d, "lagSeconds": %s}
    """
        .formatted(requests, missing, requestLag);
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
    requests += 203;

    Verdict verdict = Verdict.await(api, before, PATIENCE);

    assertThat(verdict.given()).isTrue();
    assertThat(verdict.newViolations()).isEqualTo(2);
    assertThat(verdict.eventsChecked()).isEqualTo(86);
    assertThat(verdict.requestsRead()).isEqualTo(203);
  }

  @Test
  void noVerdictWhileRequestsOfTheAttackAreUnread() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    requestLag = 5;

    assertThat(Verdict.await(api, before, PATIENCE).obstacle()).contains("not read every request");
  }

  @Test
  void noVerdictWhileTheLedgerOfTheProviderIsUnread() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    moneyLag = 5;

    assertThat(Verdict.await(api, before, PATIENCE).obstacle()).contains("not read the ledger");
  }

  @Test
  void noVerdictWhenRequestsAreMissingFromTheLog() throws Exception {
    Verdict.Before before = Verdict.Before.read(api);
    missing += 2;

    assertThat(Verdict.await(api, before, PATIENCE).obstacle()).contains("2 requests are missing");
  }

  @Test
  void auditorWithoutARequestLogCanStillJudge() throws Exception {
    withRequestLog = false;
    Verdict.Before before = Verdict.Before.read(api);

    assertThat(Verdict.await(api, before, PATIENCE).given()).isTrue();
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
