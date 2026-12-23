package dev.doublebook.edge.proxy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Reads the log from its beginning until it has seen enough. */
record WireLogReader(String bootstrapServers, JsonMapper json) {

  List<Attempt> attemptsUntil(Predicate<List<Attempt>> enough) {
    return only(Attempt.class, read(entries -> enough.test(only(Attempt.class, entries))));
  }

  List<Count> countsUntil(Predicate<List<Count>> enough) {
    return only(Count.class, read(entries -> enough.test(only(Count.class, entries))));
  }

  Object entry(String line) {
    JsonNode entry = json.readTree(line);
    return entry.has("seq")
        ? json.treeToValue(entry, Attempt.class)
        : json.treeToValue(entry, Count.class);
  }

  private List<Object> read(Predicate<List<Object>> enough) {
    List<Object> found = new ArrayList<>();
    try (KafkaConsumer<String, byte[]> consumer =
        new KafkaConsumer<>(
            Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG,
                UUID.randomUUID().toString(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                "earliest"),
            new StringDeserializer(),
            new ByteArrayDeserializer())) {
      consumer.subscribe(List.of(WireLog.TOPIC));
      Instant giveUp = Instant.now().plusSeconds(30);
      while (!enough.test(found) && Instant.now().isBefore(giveUp)) {
        consumer
            .poll(Duration.ofMillis(200))
            .forEach(record -> found.add(entry(new String(record.value()))));
      }
    }
    return found;
  }

  private static <T> List<T> only(Class<T> type, List<Object> entries) {
    return entries.stream().filter(type::isInstance).map(type::cast).toList();
  }
}
