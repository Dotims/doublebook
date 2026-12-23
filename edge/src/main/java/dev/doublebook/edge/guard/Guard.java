package dev.doublebook.edge.guard;

import dev.doublebook.edge.EdgeProperties;
import dev.doublebook.edge.Problems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Turns requests away before they reach anything that costs more than memory. */
@Component
class Guard extends OncePerRequestFilter {

  /** Refills with time, up to the burst. */
  private static final class Bucket {
    private double tokens;
    private long at = System.nanoTime();

    Bucket(int burst) {
      tokens = burst;
    }

    synchronized boolean take(EdgeProperties.Limit limit) {
      refill(limit);
      if (tokens < 1) {
        return false;
      }
      tokens--;
      return true;
    }

    synchronized boolean full(EdgeProperties.Limit limit) {
      refill(limit);
      return tokens >= limit.burst();
    }

    private void refill(EdgeProperties.Limit limit) {
      long now = System.nanoTime();
      tokens = Math.min(limit.burst(), tokens + (now - at) / 1e9 * limit.perSecond());
      at = now;
    }
  }

  private final EdgeProperties properties;
  private final Challenge challenge;
  private final ConcurrentMap<String, Bucket> buckets = new ConcurrentHashMap<>();

  Guard(EdgeProperties properties, Challenge challenge) {
    this.properties = properties;
    this.challenge = challenge;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (challenge.paused() && !request.getMethod().equals("GET")) {
      Problems.write(
          response,
          HttpStatus.SERVICE_UNAVAILABLE,
          "CHALLENGE_PAUSED",
          "The challenge is paused. The seat map and the evidence stay available");
      return;
    }
    if (!isOurAttacker(request) && !bucket(request).take(properties.limit())) {
      response.setHeader("Retry-After", "1");
      Problems.write(
          response,
          HttpStatus.TOO_MANY_REQUESTS,
          "TOO_MANY_REQUESTS",
          "Too many requests from your address");
      return;
    }
    chain.doFilter(request, response);
  }

  private Bucket bucket(HttpServletRequest request) {
    return buckets.computeIfAbsent(
        Addresses.of(request), address -> new Bucket(properties.limit().burst()));
  }

  private boolean isOurAttacker(HttpServletRequest request) {
    String key = request.getHeader("X-Attack-Key");
    return key != null
        && !properties.attackKey().isBlank()
        && MessageDigest.isEqual(
            key.getBytes(StandardCharsets.UTF_8),
            properties.attackKey().getBytes(StandardCharsets.UTF_8));
  }

  /** A full bucket says nothing more than a new one. */
  @Scheduled(fixedDelayString = "1m")
  void forgetQuietAddresses() {
    buckets.values().removeIf(bucket -> bucket.full(properties.limit()));
  }
}
