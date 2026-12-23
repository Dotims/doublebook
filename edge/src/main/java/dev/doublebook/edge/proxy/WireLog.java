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
import java.util.function.Consumer;
import org.apache.kafka.clients.CommonClientConfigs;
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
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Evidence for the auditor, written outside the core. An edge takes no attempts before the log has
 * confirmed its first entry. From then on a broker outage never stops a request.
 */
@Component
class WireLog implements HealthIndicator {

  static final String TOPIC = "wire-log";

  private static final int PARTITIONS = 6;
  private static final Duration RETENTION = Duration.ofDays(2);
  private static final Duration PAUSE = Duration.ofSeconds(1);

  /** How long lines wait for a broker that is away, as long as they fit into the buffer. */
  private static final Duration OUTAGE = Duration.ofMinutes(10);

  private static final Logger log = LoggerFactory.getLogger(WireLog.class);

  private final String edge = UUID.randomUUID().toString();
  private final AtomicLong seq = new AtomicLong();
  private final AtomicLong lost = new AtomicLong();
  private final JsonMapper json;
  private final Producer<String, byte[]> producer;
  private final Thread thread;
  private volatile boolean running = true;
  private volatile boolean open;
  private volatile boolean confirmed;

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
                50,
                // By default a client that loses its broker forgets the topic and refuses to send.
                CommonClientConfigs.METADATA_RECOVERY_STRATEGY_CONFIG,
                "none",
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG,
                (int) OUTAGE.toMillis(),
                ProducerConfig.COMPRESSION_TYPE_CONFIG,
                "lz4"),
            new StringSerializer(),
            new ByteArraySerializer());
    this.thread =
        Thread.ofVirtual().name("wire-log").start(() -> run(properties.bootstrapServers()));
  }

  boolean isOpen() {
    return open;
  }

  @Override
  public Health health() {
    return (open ? Health.up() : Health.outOfService()).build();
  }

  private void run(String bootstrapServers) {
    try {
      while (running) {
        if (confirmed) {
          send(null, count(false), failure -> confirmed = false);
        } else {
          open(bootstrapServers);
        }
        Thread.sleep(PAUSE);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Also after an outage, because a broker that lost its data has lost the topic too. */
  private void open(String bootstrapServers) throws InterruptedException {
    try (Admin admin =
        Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers))) {
      createTopic(admin);
      producer.partitionsFor(TOPIC);
      producer.send(line(null, count(false))).get();
      confirmed = true;
      open = true;
    } catch (ExecutionException | RuntimeException e) {
      log.warn("Wire log cannot be opened: {}", e.toString());
    }
  }

  private Count count(boolean last) {
    // The clock is read first, so every number given out before that moment is included.
    Instant at = Instant.now();
    return new Count(edge, seq.get(), at, last);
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
    send(session, attempt, this::missed);
  }

  private void send(String key, Object entry, Consumer<Exception> onFailure) {
    try {
      producer.send(
          line(key, entry),
          (metadata, failure) -> {
            if (failure != null) {
              onFailure.accept(failure);
            }
          });
    } catch (RuntimeException e) {
      onFailure.accept(e);
    }
  }

  private ProducerRecord<String, byte[]> line(String key, Object entry) {
    return new ProducerRecord<>(TOPIC, key, json.writeValueAsBytes(entry));
  }

  /** The auditor sees the gap in the numbers and knows that its evidence is incomplete. */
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
    running = false;
    thread.interrupt();
    if (open) {
      send(
          null,
          count(true),
          failure -> log.warn("Wire log was not closed: {}", failure.toString()));
    }
    producer.close(Duration.ofSeconds(5));
  }
}
