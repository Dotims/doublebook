package dev.doublebook.core.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param bootstrapServers broker addresses. Without them nothing is published
 * @param retention how long the broker keeps an event. Longer than any sale lives
 * @param pollInterval how long the relay rests when it has nothing to send
 * @param deliveryTimeout how long a page may take before it counts as failed
 */
@ConfigurationProperties("doublebook.outbox")
record OutboxProperties(
    String bootstrapServers,
    int partitions,
    Duration retention,
    Duration pollInterval,
    Duration deliveryTimeout) {}
