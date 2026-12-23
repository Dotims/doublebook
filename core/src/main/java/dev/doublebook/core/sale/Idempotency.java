package dev.doublebook.core.sale;

import dev.doublebook.core.api.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class Idempotency {

  public static final String KEY_HEADER = "Idempotency-Key";

  private record Stored(String operation, String requestHash, UUID resourceId) {}

  private final JdbcClient jdbc;

  Idempotency(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Runs inside the caller's transaction. Returns the resource of an earlier request with this key,
   * or empty if this request is the first and may proceed. A token can outlive its buyer, for
   * example when old data is purged. Such a request gets the same answer as an invalid token.
   */
  public Optional<UUID> begin(UUID buyerId, String key, String operation, String request) {
    requireValid(key);
    String hash = sha256(operation + "|" + request);
    // A concurrent request with the same key blocks here until the first one commits or aborts.
    int inserted =
        jdbc.sql(
                """
                INSERT INTO idempotency (buyer_id, key, operation, request_hash)
                SELECT id, :key, :operation, :hash FROM buyer WHERE id = :buyerId
                ON CONFLICT (buyer_id, key) DO NOTHING
                """)
            .param("buyerId", buyerId)
            .param("key", key)
            .param("operation", operation)
            .param("hash", hash)
            .update();
    if (inserted == 1) {
      return Optional.empty();
    }
    Stored stored =
        jdbc.sql(
                """
                SELECT operation, request_hash, resource_id
                  FROM idempotency
                 WHERE buyer_id = :buyerId AND key = :key
                """)
            .param("buyerId", buyerId)
            .param("key", key)
            .query(Stored.class)
            .optional()
            .orElseThrow(ApiException::unauthorized);
    if (!stored.operation().equals(operation) || !stored.requestHash().equals(hash)) {
      throw new ApiException(
          HttpStatus.UNPROCESSABLE_CONTENT,
          "IDEMPOTENCY_KEY_REUSED",
          "This key was used for a different request");
    }
    return Optional.of(stored.resourceId());
  }

  static void requireValid(String key) {
    if (key.length() < 8 || key.length() > 128 || !key.chars().allMatch(c -> c > 32 && c < 127)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY", "Idempotency-Key is not valid");
    }
  }

  public void complete(UUID buyerId, String key, UUID resourceId) {
    jdbc.sql(
            """
            UPDATE idempotency SET resource_id = :resourceId
             WHERE buyer_id = :buyerId AND key = :key
            """)
        .param("resourceId", resourceId)
        .param("buyerId", buyerId)
        .param("key", key)
        .update();
  }

  private static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
