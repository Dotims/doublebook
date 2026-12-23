package dev.doublebook.edge.proxy;

import dev.doublebook.edge.EdgeProperties;
import dev.doublebook.edge.Problems;
import dev.doublebook.edge.guard.Addresses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Starts a race in the attack service and passes every step on as soon as it has happened. */
@RestController
class AttackController {

  private static final int MAX_REQUEST_BYTES = 200;

  private final EdgeProperties properties;
  private final Set<String> racing = ConcurrentHashMap.newKeySet();
  private final HttpClient http =
      HttpClient.newBuilder()
          .version(HttpClient.Version.HTTP_1_1)
          .connectTimeout(Duration.ofSeconds(2))
          .build();

  AttackController(EdgeProperties properties) {
    this.properties = properties;
  }

  @GetMapping("/api/v1/attacks")
  void report(HttpServletResponse response) throws IOException {
    pass(to("/api/v1/attacks").GET().build(), response);
  }

  @GetMapping("/api/v1/attacks/last-race")
  void lastRace(HttpServletResponse response) throws IOException {
    pass(to("/api/v1/attacks/last-race").GET().build(), response);
  }

  @PostMapping("/api/v1/attacks/race-one-seat")
  void race(HttpServletRequest request, HttpServletResponse response) throws IOException {
    String address = Addresses.of(request);
    if (!racing.add(address)) {
      Problems.write(
          response,
          HttpStatus.TOO_MANY_REQUESTS,
          "RACE_IN_PROGRESS",
          "Your previous race is still running");
      return;
    }
    try {
      byte[] body = request.getInputStream().readNBytes(MAX_REQUEST_BYTES);
      pass(
          to("/api/v1/attacks/race-one-seat")
              .POST(HttpRequest.BodyPublishers.ofByteArray(body))
              .build(),
          response);
    } finally {
      racing.remove(address);
    }
  }

  private HttpRequest.Builder to(String path) {
    return HttpRequest.newBuilder(properties.attacker().resolve(path))
        .timeout(Duration.ofSeconds(40));
  }

  private void pass(HttpRequest request, HttpServletResponse response) throws IOException {
    HttpResponse<InputStream> answer;
    try {
      answer = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    } catch (IOException e) {
      unavailable(response);
      return;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      unavailable(response);
      return;
    }
    response.setStatus(answer.statusCode());
    answer.headers().firstValue("Content-Type").ifPresent(response::setContentType);
    response.setHeader("Cache-Control", "no-store");
    response.setHeader("X-Accel-Buffering", "no");
    try (InputStream steps = answer.body()) {
      OutputStream out = response.getOutputStream();
      byte[] buffer = new byte[8192];
      for (int read = steps.read(buffer); read >= 0; read = steps.read(buffer)) {
        out.write(buffer, 0, read);
        out.flush();
      }
    }
  }

  private static void unavailable(HttpServletResponse response) throws IOException {
    Problems.write(
        response,
        HttpStatus.SERVICE_UNAVAILABLE,
        "ATTACKS_UNAVAILABLE",
        "The attack service is not running right now");
  }
}
