package dev.doublebook.auditor;

import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.CloseOptions;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads the log of the edges. Its position is stored in the same transaction as what was learned
 * from the log, so no line is counted twice or skipped, whatever fails in between.
 */
final class WireFeed implements AutoCloseable {

  static final String TOPIC = "wire-log";

  /** The checks of the database wait for this feed, so it may not take long. */
  private static final Duration ROUND = Duration.ofSeconds(2);

  private static final Logger log = LoggerFactory.getLogger(WireFeed.class);

  private final String bootstrapServers;
  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;

  private Admin admin;
  private KafkaConsumer<byte[], byte[]> consumer;
  private String topicId;
  private final Map<TopicPartition, Long> stored = new HashMap<>();
  private Instant brokenAt;

  WireFeed(String bootstrapServers, JdbcClient jdbc, TransactionTemplate transaction) {
    this.bootstrapServers = bootstrapServers;
    this.jdbc = jdbc;
    this.transaction = transaction;
  }

  /**
   * Passes on what is in the log, one batch and transaction at a time. After a failure the caller
   * has to close this feed, and the next call starts from what is stored.
   *
   * @return true if nothing was left that had been in the log when this call began
   */
  boolean poll(Consumer<List<WireEntry>> reader) {
    long giveUp = System.nanoTime() + ROUND.toNanos();
    if (!connect()) {
      return !hasBeenRead();
    }
    Map<TopicPartition, Long> end = consumer.endOffsets(consumer.assignment());
    end.forEach((partition, last) -> {
      if (consumer.position(partition) > last) {
        startAgain(partition);
      }
    });
    while (end.entrySet().stream().anyMatch(e -> consumer.position(e.getKey()) < e.getValue())) {
      if (System.nanoTime() > giveUp) {
        return false;
      }
      ConsumerRecords<byte[], byte[]> records = consumer.poll(Duration.ofMillis(100));
      if (!records.isEmpty()) {
        transaction.executeWithoutResult(status -> {
          reader.accept(parse(records));
          store(records);
        });
      }
    }
    return true;
  }

  /**
   * When the broker was last seen to have lost lines without leaving a gap in the numbers, because
   * its log was cut or replaced. Null if it never was.
   */
  Instant brokenAt() {
    return brokenAt;
  }

  @Override
  public void close() {
    if (consumer != null) {
      consumer.close(CloseOptions.timeout(Duration.ZERO));
      consumer = null;
    }
    if (admin != null) {
      admin.close(Duration.ZERO);
      admin = null;
    }
    topicId = null;
  }

  /** Without a topic nobody has ever asked for a seat, or the broker has lost what they asked. */
  private boolean hasBeenRead() {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM audit.wire_position)")
        .query(Boolean.class)
        .single();
  }

  /** False if there is no such topic. */
  private boolean connect() {
    if (admin == null) {
      admin = Admin.create(clientConfig());
    }
    TopicDescription topic;
    try {
      topic = admin.describeTopics(List.of(TOPIC)).allTopicNames().get().get(TOPIC);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof UnknownTopicOrPartitionException) {
        return false;
      }
      throw new IllegalStateException(e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    if (!topic.topicId().toString().equals(topicId) || topic.partitions().size() != stored.size()) {
      open(topic);
    }
    return true;
  }

  /** A topic that was deleted and created again has a new id, and its offsets begin at 0 again. */
  private void open(TopicDescription topic) {
    if (consumer == null) {
      Map<String, Object> config = clientConfig();
      // Old lines may be gone. The default would then skip all the others too.
      config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
      consumer =
          new KafkaConsumer<>(config, new ByteArrayDeserializer(), new ByteArrayDeserializer());
    }
    String id = topic.topicId().toString();
    jdbc.sql(
            """
            WITH replaced AS (
              DELETE FROM audit.wire_position WHERE topic_id <> :topic RETURNING 1
            )
            INSERT INTO audit.wire_position (topic_id, partition, broken_at)
            SELECT :topic, generate_series(0, :partitions - 1),
                   CASE WHEN EXISTS (SELECT 1 FROM replaced) THEN clock_timestamp() END
            ON CONFLICT DO NOTHING
            """)
        .param("topic", id)
        .param("partitions", topic.partitions().size())
        .update();
    stored.clear();
    brokenAt = null;
    jdbc.sql(
            """
            SELECT partition, next_offset, broken_at
              FROM audit.wire_position WHERE topic_id = :topic ORDER BY broken_at NULLS FIRST
            """)
        .param("topic", id)
        .query(rs -> {
          stored.put(new TopicPartition(TOPIC, rs.getInt("partition")), rs.getLong("next_offset"));
          OffsetDateTime broken = rs.getObject("broken_at", OffsetDateTime.class);
          brokenAt = broken == null ? null : broken.toInstant();
        });
    consumer.assign(stored.keySet());
    stored.forEach(consumer::seek);
    topicId = id;
  }

  /**
   * A broker that lost power has forgotten its last lines, and new ones may have taken their place.
   */
  private void startAgain(TopicPartition partition) {
    log.warn("The log of {} has become shorter and is read again", partition);
    Instant now = Instant.now();
    store(partition, 0, now);
    consumer.seek(partition, 0);
    brokenAt = now;
  }

  private void store(ConsumerRecords<byte[], byte[]> records) {
    for (TopicPartition partition : records.partitions()) {
      store(partition, records.records(partition).getLast().offset() + 1, null);
    }
  }

  private void store(TopicPartition partition, long next, Instant broken) {
    int moved =
        jdbc.sql(
                """
                UPDATE audit.wire_position
                   SET next_offset = :next, broken_at = coalesce(:broken, broken_at)
                 WHERE topic_id = :topic AND partition = :partition AND next_offset = :stored
                """)
            .param("next", next)
            .param(
                "broken",
                broken == null ? null : broken.atOffset(ZoneOffset.UTC),
                Types.TIMESTAMP_WITH_TIMEZONE)
            .param("topic", topicId)
            .param("partition", partition.partition())
            .param("stored", stored.get(partition))
            .update();
    if (moved != 1) {
      throw new IllegalStateException("Another auditor has read the same part of the log");
    }
    stored.put(partition, next);
  }

  /** An unreadable line is left out. Its number is then missing, and the auditor says so. */
  private static List<WireEntry> parse(ConsumerRecords<byte[], byte[]> records) {
    List<WireEntry> entries = new ArrayList<>();
    for (ConsumerRecord<byte[], byte[]> line : records) {
      try {
        entries.add(WireParser.parse(line.value()));
      } catch (RuntimeException e) {
        log.warn("Unreadable line {} in {}: {}", line.offset(), line.partition(), e.toString());
      }
    }
    return entries;
  }

  private Map<String, Object> clientConfig() {
    Map<String, Object> config = new HashMap<>();
    config.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    config.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 2000);
    config.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 2000);
    return config;
  }
}
