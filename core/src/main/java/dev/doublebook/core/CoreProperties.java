package dev.doublebook.core;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("doublebook")
public record CoreProperties(
    String tokenSecret, Duration tokenTtl, boolean arenaEnabled, Duration reaperInterval) {}
