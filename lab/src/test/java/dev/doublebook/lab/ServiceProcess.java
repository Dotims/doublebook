package dev.doublebook.lab;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** A service in a process of its own. It can be killed at any moment and started again. */
final class ServiceProcess implements AutoCloseable {

  private final List<String> command = new ArrayList<>();
  private final URI url;
  private final URI probe;
  private final Path log;
  private Process process;

  /**
   * @param probe a path that answers 200 when the service is ready
   * @param log where the service writes what it has to say
   */
  ServiceProcess(Class<?> application, String probe, Path log, List<String> settings) {
    int port = freePort();
    url = URI.create("http://localhost:" + port);
    this.probe = url.resolve(probe);
    this.log = log;
    command.addAll(
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx256m",
            "-cp",
            System.getProperty("java.class.path"),
            application.getName(),
            "--server.port=" + port));
    command.addAll(settings);
    Runtime.getRuntime().addShutdownHook(new Thread(this::close));
  }

  static int freePort() {
    try (ServerSocket free = new ServerSocket(0)) {
      return free.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  URI url() {
    return url;
  }

  void start() throws IOException, InterruptedException {
    process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
            .start();
    Instant giveUp = Instant.now().plus(Duration.ofMinutes(2));
    while (!isReady()) {
      if (!process.isAlive() || Instant.now().isAfter(giveUp)) {
        throw new IllegalStateException("It did not start:\n" + Files.readString(log));
      }
      Thread.sleep(100);
    }
  }

  /** No warning, no goodbye. */
  void kill() {
    process.destroyForcibly().onExit().join();
  }

  private boolean isReady() throws InterruptedException {
    HttpRequest request = HttpRequest.newBuilder(probe).timeout(Duration.ofSeconds(2)).build();
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(request, BodyHandlers.discarding()).statusCode() == 200;
    } catch (IOException e) {
      return false;
    }
  }

  @Override
  public void close() {
    if (process != null) {
      kill();
    }
  }
}
