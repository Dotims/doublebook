package dev.doublebook.edge.live;

import dev.doublebook.edge.EdgeProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.InvalidOffsetException;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Follows the seat events from the moment this instance starts. Every instance needs all of them,
 * so there is no consumer group and no stored offset.
 */
@Component
class SeatFeed implements SmartLifecycle {

  private static final String TOPIC = "seat-events";
  private static final Logger log = LoggerFactory.getLogger(SeatFeed.class);

  private final LiveMaps maps;
  private final JsonMapper json;
  private final String bootstrapServers;
  private volatile boolean running;
  private volatile KafkaConsumer<String, byte[]> consumer;

  SeatFeed(LiveMaps maps, JsonMapper json, EdgeProperties properties) {
    this.maps = maps;
    this.json = json;
    this.bootstrapServers = properties.bootstrapServers();
  }

  @Override
  public void start() {
    running = true;
    Thread.ofPlatform().name("seat-feed").daemon().start(this::run);
  }

  private void run() {
    while (running) {
      try (KafkaConsumer<String, byte[]> opened = open()) {
        consumer = opened;
        follow(opened);
      } catch (WakeupException e) {
        return;
      } catch (InvalidOffsetException e) {
        log.warn("The broker no longer has the next event, starting again: {}", e.toString());
      } catch (RuntimeException e) {
        log.warn("Seat feed failed, starting again: {}", e.toString());
        rest();
      } finally {
        maps.feedLost();
      }
    }
  }

  private void follow(KafkaConsumer<String, byte[]> opened) {
    List<TopicPartition> partitions = partitions(opened);
    while (partitions.isEmpty()) {
      rest();
      partitions = partitions(opened);
    }
    opened.assign(partitions);
    opened.seekToEnd(partitions);
    // The seek is lazy. A snapshot taken before the position is known could miss a change.
    partitions.forEach(opened::position);
    maps.feedReady();
    while (running) {
      for (ConsumerRecord<String, byte[]> record : opened.poll(Duration.ofMillis(200))) {
        apply(record);
      }
    }
  }

  private void apply(ConsumerRecord<String, byte[]> record) {
    JsonNode event = json.readTree(record.value());
    char state =
        switch (event.path("type").asString()) {
          case "SEAT_HELD", "SEAT_EXTENDED" -> 'H';
          case "SEAT_SOLD" -> 'S';
          case "SEAT_FREED" -> 'F';
          default -> throw new IllegalStateException("Unknown seat event " + event);
        };
    maps.apply(
        event.path("event").asLong(),
        new SeatView.Seat(event.path("seat").asInt(), event.path("version").asLong(), state));
  }

  private static List<TopicPartition> partitions(KafkaConsumer<String, byte[]> consumer) {
    return consumer.partitionsFor(TOPIC).stream()
        .map(p -> new TopicPartition(p.topic(), p.partition()))
        .toList();
  }

  private KafkaConsumer<String, byte[]> open() {
    return new KafkaConsumer<>(
        Map.of(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
            bootstrapServers,
            ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
            "none",
            ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG,
            false),
        new StringDeserializer(),
        new ByteArrayDeserializer());
  }

  private static void rest() {
    try {
      Thread.sleep(1000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void stop() {
    running = false;
    KafkaConsumer<String, byte[]> open = consumer;
    if (open != null) {
      open.wakeup();
    }
  }

  @Override
  public boolean isRunning() {
    return running;
  }
}
