package dev.doublebook.core.identity;

import dev.doublebook.core.CoreProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Stateless session tokens: base64url(buyerId:expiryEpochSeconds) "." base64url(HMAC-SHA256). */
@Component
public class TokenService {

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

  private final SecretKeySpec key;
  private final CoreProperties properties;
  private final Clock clock = Clock.systemUTC();

  TokenService(CoreProperties properties) {
    this.properties = properties;
    byte[] secret = properties.tokenSecret().getBytes(StandardCharsets.UTF_8);
    if (secret.length < 32) {
      throw new IllegalStateException("doublebook.token-secret must be at least 32 bytes long");
    }
    this.key = new SecretKeySpec(secret, "HmacSHA256");
  }

  public record Issued(String token, Instant expiresAt) {}

  public Issued issue(UUID buyerId) {
    Instant expiresAt = clock.instant().plus(properties.tokenTtl());
    String payload = buyerId + ":" + expiresAt.getEpochSecond();
    return new Issued(token(payload.getBytes(StandardCharsets.UTF_8)), expiresAt);
  }

  public Optional<UUID> verify(String token) {
    try {
      int dot = token.indexOf('.');
      if (dot <= 0) {
        return Optional.empty();
      }
      byte[] payload = DECODER.decode(token.substring(0, dot));
      // Compared as text: decoded bytes would match for more than one spelling of a token.
      if (!MessageDigest.isEqual(
          token(payload).getBytes(StandardCharsets.UTF_8),
          token.getBytes(StandardCharsets.UTF_8))) {
        return Optional.empty();
      }
      String[] parts = new String(payload, StandardCharsets.UTF_8).split(":");
      if (parts.length != 2 || Long.parseLong(parts[1]) <= clock.instant().getEpochSecond()) {
        return Optional.empty();
      }
      return Optional.of(UUID.fromString(parts[0]));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private String token(byte[] payload) {
    return ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(sign(payload));
  }

  private byte[] sign(byte[] payload) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(key);
      return mac.doFinal(payload);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
