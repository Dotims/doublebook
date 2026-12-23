package dev.doublebook.lab;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Stands between a visitor and the core and writes the log that docs/spec/wire-log.jsonl shows. The
 * real edge cannot run in this process, because its configuration would hide the core's.
 */
final class StubEdge implements AutoCloseable {

  record Reply(int status, JsonNode body) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private final String core;
  private final KafkaProducer<String, byte[]> producer;
  private final String id = UUID.randomUUID().toString();
  private long seq;

  /** Lets a test play a core that tells the visitor something else. */
  UnaryOperator<String> answers = UnaryOperator.identity();

  Clock clock = Clock.systemUTC();

  StubEdge(String core, String bootstrapServers) {
    this.core = core;
    this.producer =
        new KafkaProducer<>(
            Map.of("bootstrap.servers", bootstrapServers),
            new StringSerializer(),
            new ByteArraySerializer());
    count();
  }

  Reply send(String method, String path, String token, String key, String body)
      throws IOException, InterruptedException {
    Instant at = clock.instant();
    Reply reply = ask(method, path, token, key, body);
    String session = token;
    JsonNode logged = reply.body();
    if (path.equals("/api/v1/sessions")) {
      session = reply.body().path("token").asString();
      logged = ((ObjectNode) reply.body().deepCopy()).without("token");
    }
    String answer = logged.isEmpty() ? "" : JSON.writeValueAsString(logged);
    write(at, method, path, session, key, body, reply.status(), answer);
    return reply;
  }

  /** The same request behind the back of the edge, so that the log knows nothing about it. */
  Reply ask(String method, String path, String token, String key, String body)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(core + path))
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .header("Content-Type", "application/json");
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    HttpResponse<String> response =
        HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    String answer = answers.apply(response.body());
    return new Reply(
        response.statusCode(), answer.isEmpty() ? JSON.createObjectNode() : JSON.readTree(answer));
  }

  /** An attempt that gets its number but never reaches the log. */
  void lose() {
    seq++;
  }

  void count() {
    count(false);
  }

  @Override
  public void close() {
    count(true);
    producer.close();
  }

  private void count(boolean last) {
    Map<String, Object> count = new LinkedHashMap<>();
    count.put("edge", id);
    count.put("count", seq);
    count.put("at", clock.instant());
    count.put("last", last);
    write(null, count);
  }

  private void write(
      Instant at,
      String method,
      String path,
      String token,
      String key,
      String request,
      int status,
      String answer) {
    String session = token == null ? null : hash(token);
    Map<String, Object> attempt = new HashMap<>();
    attempt.put("edge", id);
    attempt.put("seq", ++seq);
    attempt.put("at", at);
    attempt.put("micros", 1000);
    attempt.put("method", method);
    attempt.put("path", path);
    attempt.put("session", session);
    attempt.put("key", key);
    attempt.put("request", request);
    attempt.put("status", status);
    attempt.put("answer", answer);
    write(session, attempt);
  }

  private void write(String key, Map<String, Object> entry) {
    producer.send(new ProducerRecord<>("wire-log", key, JSON.writeValueAsBytes(entry)));
    producer.flush();
  }

  private static String hash(String token) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest, 0, 16);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
