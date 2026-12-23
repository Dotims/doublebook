package dev.doublebook.edge.proxy;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.edge.EdgeApplication;
import dev.doublebook.edge.EdgeTest;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.admin.Admin;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/** What the log says about itself. The auditor relies on it when it says how much it has seen. */
class WireLogTest extends EdgeTest {

  private static final String HOLDS = "/api/v1/events/1/holds";

  @Autowired JsonMapper json;

  /** The auditor shares no code with the edge. Its test reads the same file. */
  @Test
  void entriesLookLikeTheExamplesInTheSpecification() throws Exception {
    Path examples = Path.of(System.getProperty("doublebook.rootDir"), "docs/spec/wire-log.jsonl");

    assertThat(Files.readAllLines(examples))
        .hasSizeGreaterThan(5)
        .allSatisfy(
            line -> assertThat(json.writeValueAsString(reader().entry(line))).isEqualTo(line));
  }

  @Test
  void edgeWithoutALogTakesNoAttempts() throws Exception {
    CORE_ANSWERS.put("/api/v1/events", json(200, "[]"));
    try (ConfigurableApplicationContext edge = edge("127.0.0.1:1")) {
      HttpResponse<String> attempt = send(to(edge, HOLDS).POST(BodyPublishers.noBody()));
      HttpResponse<String> look = send(to(edge, "/api/v1/events"));

      assertThat(attempt.statusCode()).isEqualTo(503);
      assertThat(attempt.body()).contains("NOT_READY");
      assertThat(look.statusCode()).isEqualTo(200);
      assertThat(CORE_SAW).extracting(Seen::method).containsExactly("GET");
      assertThat(health(managementPort(edge))).isEqualTo(503);
    }
  }

  @Test
  void countsShowWhereTheAttemptsOfAnEdgeBeginAndEnd() throws Exception {
    String key = UUID.randomUUID().toString();
    try (ConfigurableApplicationContext edge = edge(KAFKA.getBootstrapServers())) {
      waitUntilHealthy(managementPort(edge));
      send(to(edge, HOLDS).header("Idempotency-Key", key).POST(BodyPublishers.noBody()));
      send(to(edge, HOLDS).header("Idempotency-Key", key).POST(BodyPublishers.noBody()));
    }

    List<Attempt> attempts =
        reader().attemptsUntil(all -> all.stream().filter(a -> key.equals(a.key())).count() == 2);
    String edge =
        attempts.stream().filter(a -> key.equals(a.key())).findFirst().orElseThrow().edge();
    List<Count> counts =
        reader()
            .countsUntil(all -> all.stream().anyMatch(c -> c.edge().equals(edge) && c.last()))
            .stream()
            .filter(c -> c.edge().equals(edge))
            .sorted(Comparator.comparing(Count::at))
            .toList();

    assertThat(counts.getFirst().count()).isZero();
    assertThat(counts.getLast()).extracting(Count::count, Count::last).containsExactly(2L, true);
    assertThat(counts).filteredOn(Count::last).hasSize(1);
  }

  /** Otherwise a quiet hour and a broken log would look the same. */
  @Test
  void quietEdgeKeepsCounting() throws Exception {
    List<Count> counts = reader().countsUntil(all -> all.size() > 3);

    assertThat(counts).hasSizeGreaterThan(3);
  }

  @Test
  void logThatTheBrokerHasLostIsOpenedAgain() throws Exception {
    String key = UUID.randomUUID().toString();
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
      admin.deleteTopics(List.of(WireLog.TOPIC)).all().get();
    }

    assertThat(reader().countsUntil(counts -> !counts.isEmpty())).isNotEmpty();
    send(request(HOLDS).header("Idempotency-Key", key).POST(BodyPublishers.noBody()));
    assertThat(reader().attemptsUntil(attempts -> !attempts.isEmpty()))
        .extracting(Attempt::key)
        .containsExactly(key);
  }

  private WireLogReader reader() {
    return new WireLogReader(KAFKA.getBootstrapServers(), json);
  }

  private static ConfigurableApplicationContext edge(String bootstrapServers) {
    return new SpringApplicationBuilder(EdgeApplication.class)
        .run(
            "--server.port=0",
            "--management.server.port=0",
            "--doublebook.edge.core=" + core(),
            "--doublebook.edge.bootstrap-servers=" + bootstrapServers);
  }

  private static HttpRequest.Builder to(ConfigurableApplicationContext edge, String path) {
    String port = edge.getEnvironment().getProperty("local.server.port");
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
  }

  private static int managementPort(ConfigurableApplicationContext edge) {
    return edge.getEnvironment().getRequiredProperty("local.management.port", Integer.class);
  }
}
