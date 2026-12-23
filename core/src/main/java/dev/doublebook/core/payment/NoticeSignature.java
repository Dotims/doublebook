package dev.doublebook.core.payment;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Tells a notice of the provider from one that somebody made up: "t=seconds,v1=hex(HMAC)". */
@Component
class NoticeSignature {

  private static final Pattern HEADER = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-f]{64})");
  private static final Duration TOLERANCE = Duration.ofMinutes(5);

  private final SecretKeySpec key;

  NoticeSignature(PaymentProperties properties) {
    byte[] secret = properties.webhookSecret().getBytes(StandardCharsets.UTF_8);
    if (secret.length < 32) {
      throw new IllegalStateException("The webhook secret must be at least 32 bytes long");
    }
    this.key = new SecretKeySpec(secret, "HmacSHA256");
  }

  boolean isValid(String header, byte[] body, Instant now) {
    Matcher parts = HEADER.matcher(header);
    if (!parts.matches()) {
      return false;
    }
    Instant signedAt = Instant.ofEpochSecond(Long.parseLong(parts.group(1)));
    return Duration.between(signedAt, now).abs().compareTo(TOLERANCE) <= 0
        && MessageDigest.isEqual(
            sign(parts.group(1), body), HexFormat.of().parseHex(parts.group(2)));
  }

  private byte[] sign(String seconds, byte[] body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(key);
      mac.update((seconds + ".").getBytes(StandardCharsets.UTF_8));
      return mac.doFinal(body);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
