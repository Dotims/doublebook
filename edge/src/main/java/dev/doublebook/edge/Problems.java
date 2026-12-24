package dev.doublebook.edge;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;

/** Errors the edge answers by itself, in the same shape as the errors of the core. */
public final class Problems {

  private Problems() {}

  /** The texts are constants of this module, so they need no escaping. */
  public static void write(
      HttpServletResponse response, HttpStatus status, String code, String detail)
      throws IOException {
    String problem =
        "{\"title\":\"%s\",\"status\":%d,\"detail\":\"%s\",\"code\":\"%s\"}"
            .formatted(status.getReasonPhrase(), status.value(), detail, code);
    response.setStatus(status.value());
    response.setContentType("application/problem+json");
    // A writer would add a character set to the type, and this type has none.
    response.getOutputStream().write(problem.getBytes(StandardCharsets.UTF_8));
  }
}
