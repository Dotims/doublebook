package dev.doublebook.core.outbox;

import java.util.Map;
import javax.sql.DataSource;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Without a broker address the core sells tickets all the same and publishes nothing. */
@Configuration
@ConditionalOnProperty("doublebook.outbox.bootstrap-servers")
class OutboxConfiguration {

  @Bean
  Producer<String, byte[]> outboxProducer(OutboxProperties properties) {
    int timeout = Math.toIntExact(properties.deliveryTimeout().toMillis());
    return new KafkaProducer<>(
        Map.of(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
            properties.bootstrapServers(),
            ProducerConfig.ACKS_CONFIG,
            "all",
            ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG,
            true,
            ProducerConfig.MAX_BLOCK_MS_CONFIG,
            timeout,
            ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG,
            timeout / 2,
            ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG,
            timeout),
        new StringSerializer(),
        new ByteArraySerializer());
  }

  @Bean
  Admin outboxAdmin(OutboxProperties properties) {
    return Admin.create(
        Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, properties.bootstrapServers()));
  }

  @Bean
  OutboxRelay outboxRelay(
      DataSource dataSource,
      Producer<String, byte[]> outboxProducer,
      Admin outboxAdmin,
      JsonMapper json,
      OutboxProperties properties) {
    return new OutboxRelay(dataSource, outboxProducer, outboxAdmin, json, properties);
  }
}
