package dev.doublebook.core.outbox;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.TopicExistsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes committed seat events to the broker, at least once. The sale never waits for it.
 *
 * <p>One database connection holds the leader lock, reads the events and moves the cursor. An
 * instance that loses the connection loses the lock with it and cannot move the cursor any more.
 */
final class OutboxRelay implements SmartLifecycle {

  static final String TOPIC = "seat-events";

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
  private static final long LEADER_LOCK = 18082;
  private static final int PAGE = 500;
  private static final Duration STOP_WAIT = Duration.ofSeconds(5);

  private record Position(String txid, long id) {}

  private record Row(Position position, SeatEventMessage message) {}

  private final DataSource dataSource;
  private final Producer<String, byte[]> producer;
  private final Admin admin;
  private final JsonMapper json;
  private final OutboxProperties properties;
  private volatile boolean running;
  private Thread thread;

  OutboxRelay(
      DataSource dataSource,
      Producer<String, byte[]> producer,
      Admin admin,
      JsonMapper json,
      OutboxProperties properties) {
    this.dataSource = dataSource;
    this.producer = producer;
    this.admin = admin;
    this.json = json;
    this.properties = properties;
  }

  @Override
  public void start() {
    running = true;
    thread = Thread.ofVirtual().name("outbox-relay").start(this::run);
  }

  @Override
  public void stop() {
    running = false;
    thread.interrupt();
    try {
      thread.join(STOP_WAIT);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }

  private void run() {
    while (running) {
      try (Connection connection = dataSource.getConnection()) {
        JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(connection, true));
        if (lead(jdbc)) {
          relayAsLeader(jdbc);
        }
      } catch (Exception e) {
        if (running) {
          log.warn("Relay stopped and will start again: {}", e.toString());
        }
      }
      rest();
    }
  }

  private void relayAsLeader(JdbcClient jdbc) throws InterruptedException, ExecutionException {
    try {
      // If this connection is lost, the database has to notice, or it keeps the lock for hours.
      jdbc.sql("SET idle_session_timeout = '15s'").update();
      createTopic();
      Position position = position(jdbc);
      while (running) {
        List<Row> page = page(jdbc, position);
        if (page.isEmpty()) {
          Thread.sleep(properties.pollInterval());
          continue;
        }
        publish(page);
        position = page.getLast().position();
        advance(jdbc, position);
      }
    } finally {
      // The connection goes back to a pool, so the lock would outlive this loop.
      jdbc.sql("SELECT pg_advisory_unlock(:id)").param("id", LEADER_LOCK).query().singleRow();
      jdbc.sql("RESET idle_session_timeout").update();
    }
  }

  private void createTopic() throws InterruptedException, ExecutionException {
    NewTopic topic =
        new NewTopic(TOPIC, Optional.of(properties.partitions()), Optional.empty())
            .configs(
                Map.of(
                    "retention.ms",
                    Long.toString(properties.retention().toMillis()),
                    // Only closed segments are deleted, and one stays open for 7 days by default.
                    "segment.ms",
                    Long.toString(properties.retention().dividedBy(8).toMillis())));
    try {
      admin.createTopics(List.of(topic)).all().get();
    } catch (ExecutionException e) {
      if (!(e.getCause() instanceof TopicExistsException)) {
        throw e;
      }
    }
  }

  private static boolean lead(JdbcClient jdbc) {
    return jdbc.sql("SELECT pg_try_advisory_lock(:id)")
        .param("id", LEADER_LOCK)
        .query(Boolean.class)
        .single();
  }

  private static Position position(JdbcClient jdbc) {
    return jdbc.sql("SELECT CAST(txid AS text) AS txid, id FROM outbox_cursor WHERE topic = :topic")
        .param("topic", TOPIC)
        .query(Position.class)
        .single();
  }

  /** Events of transactions below the horizon only: no older one can still commit. */
  private static List<Row> page(JdbcClient jdbc, Position after) {
    return jdbc.sql(
            """
            SELECT CAST(e.txid AS text) AS position_txid, e.id, e.event_id, e.seat_no,
                   e.seat_version, e.type, e.occurred_at, e.hold_id, e.ticket_id, e.buyer_id,
                   CAST(e.data->>'deadline' AS timestamptz) AS deadline
              FROM domain_event e
             WHERE (e.txid, e.id) > (CAST(:txid AS xid8), :id)
               AND e.txid < pg_snapshot_xmin(pg_current_snapshot())
             ORDER BY e.txid, e.id
             LIMIT :page
            """)
        .param("txid", after.txid())
        .param("id", after.id())
        .param("page", PAGE)
        .query(OutboxRelay::row)
        .list();
  }

  private static Row row(ResultSet rs, int n) throws SQLException {
    return new Row(
        new Position(rs.getString("position_txid"), rs.getLong("id")),
        new SeatEventMessage(
            rs.getLong("event_id"),
            rs.getInt("seat_no"),
            rs.getLong("seat_version"),
            rs.getString("type"),
            instant(rs, "occurred_at"),
            rs.getObject("hold_id", UUID.class),
            instant(rs, "deadline"),
            rs.getObject("ticket_id", UUID.class),
            rs.getObject("buyer_id", UUID.class)));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }

  private void publish(List<Row> page) throws InterruptedException, ExecutionException {
    List<Future<RecordMetadata>> sent =
        page.stream().map(Row::message).map(this::record).map(producer::send).toList();
    producer.flush();
    for (Future<RecordMetadata> each : sent) {
      each.get();
    }
  }

  /** Keyed by the event, so everything about one sale is in one partition. */
  private ProducerRecord<String, byte[]> record(SeatEventMessage message) {
    return new ProducerRecord<>(
        TOPIC, Long.toString(message.event()), json.writeValueAsBytes(message));
  }

  private static void advance(JdbcClient jdbc, Position position) {
    jdbc.sql(
            """
            UPDATE outbox_cursor SET txid = CAST(:txid AS xid8), id = :id WHERE topic = :topic
            """)
        .param("txid", position.txid())
        .param("id", position.id())
        .param("topic", TOPIC)
        .update();
  }

  private static void rest() {
    try {
      Thread.sleep(1000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
