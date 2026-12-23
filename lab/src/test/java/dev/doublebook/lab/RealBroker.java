package dev.doublebook.lab;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.testcontainers.kafka.KafkaContainer;

/** A broker that keeps the log of the edges, and the ways in which it can lose some of it. */
final class RealBroker {

  private static final String LOG = "wire-log";
  private static final int PARTITIONS = 6;

  private final KafkaContainer kafka =
      new KafkaContainer("apache/kafka-native:4.4.0")
          .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

  RealBroker() {
    kafka.start();
    createLog();
  }

  String address() {
    return kafka.getBootstrapServers();
  }

  void stop() {
    kafka.stop();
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
