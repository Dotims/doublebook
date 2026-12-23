package dev.doublebook.core.payment;

import dev.doublebook.core.api.ApiException;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Takes notices from the provider. A notice decides nothing. It only makes the driver ask the
 * provider now and not later, so it does not matter whether one is lost, late or repeated.
 */
@RestController
class NoticeController {

  record Notice(String id, String type, About payment) {}

  record About(UUID reference, Integer capturedCents, Integer refundedCents) {}

  private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
  private static final Pattern TYPE = Pattern.compile("payment\\.[a-z]{2,20}");

  private final NoticeSignature signature;
  private final JsonMapper json;
  private final TransactionTemplate tx;
  private final Payments payments;

  NoticeController(
      NoticeSignature signature, JsonMapper json, TransactionTemplate tx, Payments payments) {
    this.signature = signature;
    this.json = json;
    this.tx = tx;
    this.payments = payments;
  }

  @PostMapping("/api/v1/webhooks/payments")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void take(@RequestHeader("Payment-Signature") String signed, @RequestBody byte[] body) {
    if (!signature.isValid(signed, body, Instant.now())) {
      throw new ApiException(
          HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "The payment provider did not sign this");
    }
    Notice notice = read(body);
    String type = notice.type().substring("payment.".length()).toUpperCase(Locale.ROOT);
    UUID purchase = notice.payment().reference();
    Integer cents =
        switch (type) {
          case "CAPTURED" -> notice.payment().capturedCents();
          case "REFUNDED" -> notice.payment().refundedCents();
          default -> null;
        };
    tx.executeWithoutResult(status ->
        payments
            .note(purchase, notice.id(), "NOTICE_" + type, cents, null)
            .filter(times -> times == 1)
            .ifPresent(first -> payments.wake(purchase, type.equals("CAPTURED"))));
  }

  private Notice read(byte[] body) {
    try {
      Notice notice = json.readValue(body, Notice.class);
      if (notice != null
          && matches(ID, notice.id())
          && matches(TYPE, notice.type())
          && notice.payment() != null
          && notice.payment().reference() != null) {
        return notice;
      }
    } catch (JacksonException e) {
      // Refused below, like a notice that lacks something.
    }
    throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Not a valid notice");
  }

  private static boolean matches(Pattern pattern, String text) {
    return text != null && pattern.matcher(text).matches();
  }
}
