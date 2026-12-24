package dev.doublebook.core.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.core.IntegrationTest;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.payment.CheckoutService;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.SaleViews.HoldView;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/** What reaches the broker is what the database committed, whatever happens to the broker. */
@DirtiesContext
class OutboxRelayTest extends IntegrationTest {

  private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:4.4.0");

  @Autowired Catalog catalog;
  @Autowired HoldService holds;
  @Autowired CheckoutService checkouts;
  @Autowired OutboxRelay relay;
  @Autowired JsonMapper json;

  @DynamicPropertySource
  static void broker(DynamicPropertyRegistry registry) {
    KAFKA.start();
    registry.add("doublebook.outbox.bootstrap-servers", KAFKA::getBootstrapServers);
    registry.add("doublebook.outbox.delivery-timeout", () -> "2s");
  }

  @AfterAll
  static void stop() {
    KAFKA.stop();
  }

  @Test
  void streamEndsInTheStateOfTheSeatTable() {
    long event = catalog.createEvent("outbox", Catalog.Layout.single(4), 60, 5000);
    sellSeatsOneAndTwo(event);
    HoldView released = holds.create(newBuyer(), event, List.of(3), key()).body();
    holds.release(ownerOf(released), released.holdId());

    List<SeatEventMessage> messages = read(event, 8);

    assertThat(messages).hasSize(8);
    assertThat(newestOf(messages)).isEqualTo(seatTable(event));
  }

  @Test
  void saleGoesOnWithoutTheBrokerAndNothingIsLost() {
    long event = catalog.createEvent("outage", Catalog.Layout.single(4), 60, 5000);
    KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
    try {
      sellSeatsOneAndTwo(event);
    } finally {
      KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
    }

    assertThat(newestOf(read(event, 6))).isEqualTo(seatTable(event));
  }

  @Test
  void crashBeforeTheCursorMovesSendsEventsAgainAndChangesNothing() {
    long event = catalog.createEvent("again", Catalog.Layout.single(4), 60, 5000);
    sellSeatsOneAndTwo(event);
    read(event, 6);

    relay.stop();
    jdbc.sql("UPDATE outbox_cursor SET txid = '0', id = 0").update();
    relay.start();

    List<SeatEventMessage> messages = read(event, 12);
    assertThat(messages).hasSize(12);
    assertThat(newestOf(messages)).isEqualTo(seatTable(event));
  }

  private void sellSeatsOneAndTwo(long event) {
    UUID buyer = newBuyer();
    HoldView hold = holds.create(buyer, event, List.of(1, 2), key()).body();
    checkouts.checkout(buyer, hold.holdId(), "ok", key());
  }

  private UUID ownerOf(HoldView hold) {
    return jdbc.sql("SELECT buyer_id FROM hold WHERE id = :id")
        .param("id", hold.holdId())
        .query(UUID.class)
        .single();
  }

  /** Reads the topic from its beginning until the event has as many messages as expected. */
  private List<SeatEventMessage> read(long event, int expected) {
    List<SeatEventMessage> found = new ArrayList<>();
    try (KafkaConsumer<String, byte[]> consumer =
        new KafkaConsumer<>(
            Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
            new StringDeserializer(),
            new ByteArrayDeserializer())) {
      Instant giveUp = Instant.now().plusSeconds(90);
      List<TopicPartition> partitions = partitions(consumer);
      while (partitions.isEmpty() && Instant.now().isBefore(giveUp)) {
        partitions = partitions(consumer);
      }
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      while (found.size() < expected && Instant.now().isBefore(giveUp)) {
        consumer
            .poll(Duration.ofMillis(200))
            .forEach(record -> {
              if (record.key().equals(Long.toString(event))) {
                found.add(json.readValue(record.value(), SeatEventMessage.class));
              }
            });
      }
    }
    return found;
  }

  /** Empty until the relay has started and created the topic. */
  private static List<TopicPartition> partitions(KafkaConsumer<String, byte[]> consumer) {
    return consumer.partitionsFor(OutboxRelay.TOPIC).stream()
        .map(p -> new TopicPartition(p.topic(), p.partition()))
        .toList();
  }

  /** The rule every consumer follows: the highest version of a seat wins. */
  private static Map<Integer, String> newestOf(List<SeatEventMessage> messages) {
    Map<Integer, SeatEventMessage> newest = new TreeMap<>();
    messages.forEach(m -> newest.merge(m.seat(), m, (a, b) -> a.version() >= b.version() ? a : b));
    Map<Integer, String> state = new TreeMap<>();
    newest.forEach((seat, m) -> state.put(seat, m.version() + " " + m.type()));
    return state;
  }

  private Map<Integer, String> seatTable(long event) {
    Map<Integer, String> state = new TreeMap<>();
    jdbc.sql(
            """
            SELECT seat_no, version || ' SEAT_' || replace(status, 'FREE', 'FREED') AS state
              FROM seat WHERE event_id = :event AND version > 0
            """)
        .param("event", event)
        .query((rs, n) -> state.put(rs.getInt("seat_no"), rs.getString("state")))
        .list();
    return state;
  }
}
