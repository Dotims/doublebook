package dev.doublebook.edge.live;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.contract.Contract;
import dev.doublebook.edge.EdgeTest;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class LiveMapTest extends EdgeTest {

  // A healthy edge may still be joining the feed, and until then every map is a 503.
  @BeforeEach
  void waitForTheFeed() throws Exception {
    CORE_ANSWERS.put("/api/v1/events/10", json(404, "{}"));
    while (send(request("/api/v1/events/10/live")).statusCode() != 404) {
      Thread.sleep(100);
    }
  }

  @Test
  void visitorGetsASnapshotAndThenTheChanges() throws Exception {
    twoSeats(
        11,
        json(
            200,
            "[{\"no\":1,\"status\":\"SOLD\",\"version\":2},{\"no\":2,\"status\":\"FREE\",\"version\":0}]"));

    try (BufferedReader stream = watch(11)) {
      String snapshot = data(stream);
      assertThat(snapshot).isEqualTo("{\"seats\":\"SF\"}");
      publish(11, 2, 1, "SEAT_HELD");
      String change = data(stream);
      assertThat(change).isEqualTo("{\"F\":[],\"H\":[2],\"S\":[]}");
      Contract.checkMessage("SeatsSnapshot", snapshot);
      Contract.checkMessage("SeatsChange", change);
      publish(11, 2, 2, "SEAT_EXTENDED");
      publish(11, 2, 3, "SEAT_FREED");
      assertThat(data(stream)).isEqualTo("{\"F\":[2],\"H\":[],\"S\":[]}");
    }
  }

  /** The gap that naive code has: the change happens after the snapshot was read. */
  @Test
  void numberThatIsTooLargeIsRefusedLikeEverythingElse() throws Exception {
    HttpResponse<String> answer = send(request("/api/v1/events/99999999999999999999/live"));

    assertThat(answer.statusCode()).isEqualTo(400);
    assertThat(answer.body()).contains("INVALID_REQUEST");
  }

  @Test
  void changeDuringTheSnapshotIsNotLost() throws Exception {
    CountDownLatch snapshotAsked = new CountDownLatch(1);
    CountDownLatch snapshotMayLeave = new CountDownLatch(1);
    twoSeats(
        12,
        exchange -> {
          snapshotAsked.countDown();
          try {
            snapshotMayLeave.await(20, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          json(
                  200,
                  "[{\"no\":1,\"status\":\"FREE\",\"version\":0},{\"no\":2,\"status\":\"FREE\",\"version\":0}]")
              .to(exchange);
        });
    Thread.ofVirtual()
        .start(() -> {
          try {
            snapshotAsked.await();
            publish(12, 1, 1, "SEAT_HELD");
            // Long enough for the change to pass through the broker before the snapshot is applied.
            Thread.sleep(1500);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          snapshotMayLeave.countDown();
        });

    try (BufferedReader stream = watch(12)) {
      assertThat(data(stream)).isEqualTo("{\"seats\":\"HF\"}");
    }
  }

  @Test
  void unknownEventGets404() throws Exception {
    CORE_ANSWERS.put("/api/v1/events/13", json(404, "{\"code\":\"EVENT_NOT_FOUND\"}"));

    assertThat(send(request("/api/v1/events/13/live")).statusCode()).isEqualTo(404);
  }

  @Test
  void coreThatFailsGivesAnAnswerAndNoStream() throws Exception {
    CORE_ANSWERS.put("/api/v1/events/14", json(500, "{}"));

    HttpResponse<String> answer = send(request("/api/v1/events/14/live"));

    assertThat(answer.statusCode()).isEqualTo(503);
    assertThat(answer.body()).contains("LIVE_MAP_UNAVAILABLE");
  }

  private static void twoSeats(long event, Answer seats) {
    CORE_ANSWERS.put("/api/v1/events/" + event, json(200, "{\"id\":" + event + ",\"seats\":2}"));
    CORE_ANSWERS.put("/api/v1/events/" + event + "/seats", seats);
  }

  private BufferedReader watch(long event) throws Exception {
    HttpResponse<InputStream> answer =
        HTTP.send(
            request("/api/v1/events/" + event + "/live").build(),
            HttpResponse.BodyHandlers.ofInputStream());
    assertThat(answer.statusCode()).isEqualTo(200);
    assertThat(answer.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("text/event-stream");
    return new BufferedReader(new InputStreamReader(answer.body(), StandardCharsets.UTF_8));
  }

  /** The data of the next frame. */
  private static String data(BufferedReader stream) throws Exception {
    String line = stream.readLine();
    while (line != null && !line.startsWith("data: ")) {
      line = stream.readLine();
    }
    return line == null ? null : line.substring(6);
  }

  private static void publish(long event, int seat, long version, String type) {
    String json =
        "{\"event\":%d,\"seat\":%d,\"version\":%d,\"type\":\"%s\"}"
            .formatted(event, seat, version, type);
    try (KafkaProducer<String, String> producer =
        new KafkaProducer<>(
            Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
            new StringSerializer(),
            new StringSerializer())) {
      producer.send(new ProducerRecord<>("seat-events", Long.toString(event), json));
    }
  }
}
