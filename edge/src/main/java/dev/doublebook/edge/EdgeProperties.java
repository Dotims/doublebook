package dev.doublebook.edge;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param attackKey lets our own attack service pass the request limit
 */
@ConfigurationProperties("doublebook.edge")
public record EdgeProperties(
    URI core,
    URI auditor,
    URI attacker,
    String bootstrapServers,
    String attackKey,
    int maxBodyBytes,
    Limit limit,
    Live live) {

  /**
   * @param perSecond requests an address may send in the long run
   * @param burst requests it may send at once after a quiet moment
   */
  public record Limit(int perSecond, int burst) {}

  /**
   * @param tick how long changes are collected before they are sent
   * @param streams open streams on this instance
   */
  public record Live(Duration tick, Duration heartbeat, int streams, int streamsPerAddress) {}
}
