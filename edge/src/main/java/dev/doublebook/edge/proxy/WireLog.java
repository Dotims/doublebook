package dev.doublebook.edge.proxy;

import dev.doublebook.edge.EdgeProperties;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Evidence for the auditor, written outside the core. A broker outage never stops a request. */
@Component
class WireLog {

  static final String TOPIC = "wire-log";

  private static final int PARTITIONS = 6;
  private static final Duration RETENTION = Duration.ofDays(2);

  private static final Logger log = LoggerFactory.getLogger(WireLog.class);

  private final String edge = UUID.randomUUID().toString();
  private final AtomicLong seq = new AtomicLong();
  private final AtomicLong lost = new AtomicLong();
  private final JsonMapper json;
  private final Producer<String, byte[]> producer;
  private volatile boolean open = true;

  WireLog(EdgeProperties properties, JsonMapper json) {
    this.json = json;
    this.producer =
        new KafkaProducer<>(
            Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
                properties.bootstrapServers(),
                ProducerConfig.ACKS_CONFIG,
                "all",
                ProducerConfig.MAX_BLOCK_MS_CONFIG,
                50),
            new StringSerializer(),
            new ByteArraySerializer());
    Thread.ofVirtual().name("wire-log").start(() -> prepare(properties.bootstrapServers()));
  }

  /** The first send waits until the producer knows its topic. That wait belongs here. */
  private void prepare(String bootstrapServers) {
    while (open) {
      try (Admin admin =
          Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
        createTopic(admin);
        producer.partitionsFor(TOPIC);
        return;
      } catch (ExecutionException | RuntimeException e) {
        log.warn("Wire log is not ready yet: {}", e.toString());
        rest();
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  private static void createTopic(Admin admin) throws InterruptedException, ExecutionException {
    NewTopic topic =
        new NewTopic(TOPIC, Optional.of(PARTITIONS), Optional.empty())
            .configs(
                Map.of(
                    "retention.ms",
                    Long.toString(RETENTION.toMillis()),
                    // Only closed segments are deleted, and one stays open for 7 days by default.
                    "segment.ms",
                    Long.toString(RETENTION.dividedBy(8).toMillis())));
    try {
      admin.createTopics(List.of(topic)).all().get();
    } catch (ExecutionException e) {
      if (!(e.getCause() instanceof TopicExistsException)) {
        throw e;
      }
    }
  }

  private static void rest() {
    try {
      Thread.sleep(1000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  void record(
      Instant at,
      long micros,
      String method,
      String path,
      String token,
      String key,
      byte[] request,
      int status,
      byte[] answer) {
    String session = token == null ? null : hash(token);
    String text = new String(answer, StandardCharsets.UTF_8);
    if (path.equals("/api/v1/sessions") && status == 201) {
      ObjectNode issued = (ObjectNode) json.readTree(answer);
      JsonNode secret = issued.remove("token");
      session = hash(secret.asString());
      text = json.writeValueAsString(issued);
    }
    Attempt attempt =
        new Attempt(
            edge,
            seq.incrementAndGet(),
            at,
            micros,
            method,
            path,
            session,
            key,
            new String(request, StandardCharsets.UTF_8),
            status,
            text);
    try {
      producer.send(
          new ProducerRecord<>(TOPIC, session, json.writeValueAsBytes(attempt)),
          (metadata, failure) -> {
            if (failure != null) {
              missed(failure);
            }
          });
    } catch (RuntimeException e) {
      missed(e);
    }
  }

  /** The auditor sees the gap in the sequence and knows that its evidence is incomplete. */
  private void missed(Exception e) {
    if (lost.incrementAndGet() % 1000 == 1) {
      log.warn("Wire log is losing records, {} so far: {}", lost.get(), e.toString());
    }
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

  @PreDestroy
  void close() {
    open = false;
    producer.close(Duration.ofSeconds(5));
  }
}
