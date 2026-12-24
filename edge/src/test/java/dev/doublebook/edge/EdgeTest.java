package dev.doublebook.edge;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.doublebook.contract.Contract;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/** The edge between a real broker and a stub core that remembers what it was asked. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "doublebook.edge.attack-key=our-own-attacker",
      "doublebook.edge.limit.per-second=1",
      "doublebook.edge.limit.burst=1000"
    })
public abstract class EdgeTest {

  /** One request as the core received it. */
  protected record Seen(String method, String path, Map<String, List<String>> headers) {}

  /** What the stub answers to a path. */
  protected interface Answer {
    void to(HttpExchange exchange) throws IOException;
  }

  /** Like the broker of the real stack, it creates no topic that nobody asked for. */
  protected static final KafkaContainer KAFKA =
      new KafkaContainer("apache/kafka-native:4.4.0")
          .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

  protected static final Map<String, Answer> CORE_ANSWERS = new ConcurrentHashMap<>();
  protected static final List<Seen> CORE_SAW = new CopyOnWriteArrayList<>();
  protected static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private static final HttpServer CORE = startCore();

  static {
    // A fixed port, so that the broker still has its address after a restart.
    KAFKA.setPortBindings(List.of(freePort() + ":9092"));
    KAFKA.start();
    createSeatEventsTopic();
  }

  @Value("${local.server.port}")
  protected int port;

  @Value("${local.management.port}")
  protected int managementPort;

  @DynamicPropertySource
  static void surroundings(DynamicPropertyRegistry registry) {
    registry.add("doublebook.edge.core", EdgeTest::core);
    registry.add("doublebook.edge.auditor", EdgeTest::core);
    registry.add("doublebook.edge.attacker", EdgeTest::core);
    registry.add("doublebook.edge.bootstrap-servers", KAFKA::getBootstrapServers);
  }

  @BeforeEach
  void forget() throws Exception {
    waitUntilHealthy(managementPort);
    CORE_ANSWERS.clear();
    CORE_SAW.clear();
  }

  /** Until then an edge takes no attempts. */
  protected static void waitUntilHealthy(int managementPort) throws Exception {
    Instant giveUp = Instant.now().plusSeconds(90);
    while (health(managementPort) != 200) {
      assertThat(Instant.now()).isBefore(giveUp);
      Thread.sleep(100);
    }
  }

  protected static int health(int managementPort) throws Exception {
    URI health = URI.create("http://127.0.0.1:" + managementPort + "/actuator/health");
    return send(HttpRequest.newBuilder(health)).statusCode();
  }

  protected static String core() {
    return "http://127.0.0.1:" + CORE.getAddress().getPort();
  }

  protected HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
  }

  /** The stub makes its answers up. What the edge refuses by itself has to be as described. */
  protected static HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
    HttpRequest request = builder.build();
    HttpResponse<String> answer = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    if (answer.headers().firstValue("Content-Type").orElse("").startsWith("application/problem")) {
      Contract.check(request.method(), request.uri().getRawPath(), answer);
    }
    return answer;
  }

  protected static Answer json(int status, String body) {
    return exchange -> {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
      }
    };
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** In production the core creates this topic. */
  private static void createSeatEventsTopic() {
    try (Admin admin =
        Admin.create(
            Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
      admin.createTopics(List.of(new NewTopic("seat-events", 3, (short) 1))).all().get();
    } catch (InterruptedException | ExecutionException e) {
      throw new IllegalStateException(e);
    }
  }

  private static HttpServer startCore() {
    try {
      HttpServer server =
          HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.createContext(
          "/",
          exchange -> {
            String path = exchange.getRequestURI().toString();
            CORE_SAW.add(
                new Seen(
                    exchange.getRequestMethod(), path, Map.copyOf(exchange.getRequestHeaders())));
            exchange.getRequestBody().readAllBytes();
            CORE_ANSWERS.getOrDefault(path, json(404, "{\"code\":\"NOT_FOUND\"}")).to(exchange);
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
