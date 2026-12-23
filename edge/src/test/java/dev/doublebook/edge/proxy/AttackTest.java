package dev.doublebook.edge.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.edge.EdgeTest;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class AttackTest extends EdgeTest {

  private static final String RACE = "/api/v1/attacks/race-one-seat";

  /** The console draws each request when it ends, so a step must not wait for the next one. */
  @Test
  void stepsArriveOneByOneAndTheSecondRaceWaitsForTheFirst() throws Exception {
    CountDownLatch firstStepSeen = new CountDownLatch(1);
    CORE_ANSWERS.put(
        RACE,
        exchange -> {
          exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
          exchange.sendResponseHeaders(200, 0);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write("{\"type\":\"start\"}\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            firstStepSeen.await(20, TimeUnit.SECONDS);
            out.write("{\"type\":\"verdict\"}\n".getBytes(StandardCharsets.UTF_8));
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        });

    HttpResponse<InputStream> race =
        HTTP.send(
            request(RACE).POST(BodyPublishers.ofString("{\"buyers\":2}")).build(),
            HttpResponse.BodyHandlers.ofInputStream());
    try (BufferedReader steps =
        new BufferedReader(new InputStreamReader(race.body(), StandardCharsets.UTF_8))) {
      assertThat(steps.readLine()).isEqualTo("{\"type\":\"start\"}");
      HttpResponse<String> second =
          send(request(RACE).POST(BodyPublishers.ofString("{\"buyers\":2}")));
      assertThat(second.statusCode()).isEqualTo(429);
      assertThat(second.body()).contains("RACE_IN_PROGRESS");
      firstStepSeen.countDown();
      assertThat(steps.readLine()).isEqualTo("{\"type\":\"verdict\"}");
    }
  }
}
