package dev.doublebook.edge.proxy;

import dev.doublebook.edge.EdgeProperties;
import dev.doublebook.edge.Problems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Passes requests on to the core and the auditor. Only listed headers cross in either direction.
 */
@RestController
class ProxyController {

  // A dot, a semicolon or an escape could turn a public path into another address of the core.
  private static final Pattern PUBLIC_PATH = Pattern.compile("/api/v1(/[A-Za-z0-9-]+)+");
  private static final Set<String> WRITES = Set.of("POST", "DELETE");

  /** A buyer whose payment takes longer is told about the tickets here. */
  private static final String PURCHASES = "/api/v1/purchases/";

  private static final List<String> REQUEST_HEADERS =
      List.of("Authorization", "Idempotency-Key", "Payment-Signature", "Content-Type");
  private static final List<String> ANSWER_HEADERS =
      List.of(
          "Allow",
          "Cache-Control",
          "Content-Type",
          "Idempotent-Replay",
          "Retry-After",
          "Server-Timing");

  private final EdgeProperties properties;
  private final WireLog wireLog;
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(2))
          .executor(Executors.newVirtualThreadPerTaskExecutor())
          .build();

  ProxyController(EdgeProperties properties, WireLog wireLog) {
    this.properties = properties;
    this.wireLog = wireLog;
  }

  @RequestMapping(
      path = "/api/v1/audit/**",
      method = {RequestMethod.GET})
  void auditor(HttpServletRequest request, HttpServletResponse response) throws IOException {
    forward(properties.auditor(), request, response);
  }

  @RequestMapping(
      path = "/api/v1/**",
      method = {RequestMethod.GET, RequestMethod.POST, RequestMethod.DELETE})
  void core(HttpServletRequest request, HttpServletResponse response) throws IOException {
    forward(properties.core(), request, response);
  }

  private void forward(URI target, HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    String path = request.getRequestURI();
    if (!PUBLIC_PATH.matcher(path).matches()) {
      Problems.write(response, HttpStatus.NOT_FOUND, "NOT_FOUND", "No such address");
      return;
    }
    boolean evidence = WRITES.contains(request.getMethod()) || path.startsWith(PURCHASES);
    if (evidence && !wireLog.isOpen()) {
      Problems.write(
          response,
          HttpStatus.SERVICE_UNAVAILABLE,
          "NOT_READY",
          "The sale is starting and takes no requests yet. Try again in a moment");
      return;
    }
    byte[] body = request.getInputStream().readNBytes(properties.maxBodyBytes() + 1);
    if (body.length > properties.maxBodyBytes()) {
      Problems.write(
          response, HttpStatus.CONTENT_TOO_LARGE, "BODY_TOO_LARGE", "The body is too large");
      return;
    }
    if (!isText(body)) {
      Problems.write(response, HttpStatus.BAD_REQUEST, "NOT_TEXT", "The body is not text in UTF-8");
      return;
    }
    HttpRequest.Builder forwarded = HttpRequest.newBuilder(target.resolve(path));
    for (String name : REQUEST_HEADERS) {
      String value = request.getHeader(name);
      if (value != null) {
        forwarded.header(name, name.equals("Content-Type") ? withoutParameters(value) : value);
      }
    }
    forwarded
        .timeout(Duration.ofSeconds(20))
        .method(request.getMethod(), HttpRequest.BodyPublishers.ofByteArray(body));

    Instant at = Instant.now();
    long start = System.nanoTime();
    HttpResponse<byte[]> answer;
    try {
      answer = http.send(forwarded.build(), HttpResponse.BodyHandlers.ofByteArray());
    } catch (IOException e) {
      answer = null;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      answer = null;
    }
    if (evidence) {
      wireLog.record(
          at,
          (System.nanoTime() - start) / 1000,
          request.getMethod(),
          path,
          bearer(request),
          request.getHeader("Idempotency-Key"),
          body,
          answer == null ? 0 : answer.statusCode(),
          answer == null ? new byte[0] : answer.body());
    }
    if (answer == null) {
      Problems.write(
          response,
          HttpStatus.BAD_GATEWAY,
          "NO_ANSWER",
          "No answer from the core. Repeat the request with the same Idempotency-Key");
      return;
    }
    response.setStatus(answer.statusCode());
    for (String name : ANSWER_HEADERS) {
      answer.headers().firstValue(name).ifPresent(value -> response.setHeader(name, value));
    }
    response.getOutputStream().write(answer.body());
  }

  /** What the wire log keeps has to be what the core reads, so both get UTF-8 or nothing. */
  private static boolean isText(byte[] body) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .decode(ByteBuffer.wrap(body))
          .chars()
          .noneMatch(c -> c == 0);
    } catch (CharacterCodingException e) {
      return false;
    }
  }

  private static String withoutParameters(String contentType) {
    return contentType.split(";", 2)[0].strip();
  }

  private static String bearer(HttpServletRequest request) {
    String header = request.getHeader("Authorization");
    return header == null || !header.startsWith("Bearer ") ? null : header.substring(7);
  }
}
