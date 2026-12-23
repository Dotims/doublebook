package dev.doublebook.core;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param saleLifetime how long a public sale stays open
 * @param arenaLifetime how long an event for attack runs stays open
 * @param arenaSeatLimit seats in all arena events that have not been deleted yet
 */
@ConfigurationProperties("doublebook")
public record CoreProperties(
    String tokenSecret,
    Duration tokenTtl,
    boolean arenaEnabled,
    Duration saleLifetime,
    Duration arenaLifetime,
    int arenaSeatLimit,
    Duration reaperInterval,
    Duration purgeInterval) {}
