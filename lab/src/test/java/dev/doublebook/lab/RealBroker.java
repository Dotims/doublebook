package dev.doublebook.lab;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A broker with the log of the edges and the changes of seats, and what can happen to it. */
final class RealBroker {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String LOG = "wire-log";
  private static final int PARTITIONS = 6;

  private final KafkaContainer kafka =
      new KafkaContainer("apache/kafka-native:4.4.0")
          .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

  RealBroker() {
    // A fixed port, so that the broker still has its address after a restart.
    kafka.setPortBindings(List.of(ServiceProcess.freePort() + ":9092"));
    kafka.start();
    createLog();
  }

  String address() {
    return kafka.getBootstrapServers();
  }

  void stop() {
    kafka.stop();
  }

  /** As in a crash: nothing is written to the disk and nobody is told. */
  void kill() {
    kafka.getDockerClient().killContainerCmd(kafka.getContainerId()).exec();
  }

  void restart() {
    kafka.getDockerClient().startContainerCmd(kafka.getContainerId()).exec();
  }

  void freeze() {
    kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
  }

  void unfreeze() {
    kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec();
  }

  void createLog() {
    ask(admin -> admin.createTopics(List.of(new NewTopic(LOG, PARTITIONS, (short) 1))).all());
  }

  void deleteLog() {
    ask(admin -> admin.deleteTopics(List.of(LOG)).all());
  }

  /** What happens to lines that are older than the retention time. */
  void deleteLines() {
    Map<TopicPartition, RecordsToDelete> everything =
        IntStream.range(0, PARTITIONS)
            .mapToObj(partition -> new TopicPartition(LOG, partition))
            .collect(Collectors.toMap(p -> p, p -> RecordsToDelete.beforeOffset(-1)));
    ask(admin -> admin.deleteRecords(everything).all());
  }

  /**
   * @param changes what has to be there, as "seat:version"
   * @return what is still not there when the patience is over
   */
  Set<String> missingSeatEvents(long event, Set<String> changes, Duration patience) {
    Set<String> missing = new TreeSet<>(changes);
    Instant giveUp = Instant.now().plus(patience);
    try (KafkaConsumer<String, byte[]> consumer =
        new KafkaConsumer<>(
            Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, address()),
            new StringDeserializer(),
            new ByteArrayDeserializer())) {
      List<TopicPartition> partitions =
          consumer.partitionsFor("seat-events").stream()
              .map(p -> new TopicPartition(p.topic(), p.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      while (!missing.isEmpty() && Instant.now().isBefore(giveUp)) {
        for (ConsumerRecord<String, byte[]> each : consumer.poll(Duration.ofMillis(200))) {
          if (each.key().equals(Long.toString(event))) {
            JsonNode change = JSON.readTree(each.value());
            missing.remove(change.path("seat").asInt() + ":" + change.path("version").asLong());
          }
        }
      }
    }
    return missing;
  }

  private void ask(Function<Admin, KafkaFuture<Void>> request) {
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", address()))) {
      while (true) {
        try {
          request.apply(admin).get();
          return;
        } catch (ExecutionException e) {
          // The broker needs a moment to forget a deleted topic.
          if (!(e.getCause() instanceof TopicExistsException)) {
            throw new IllegalStateException(e.getCause());
          }
          Thread.sleep(100);
        }
      }
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
