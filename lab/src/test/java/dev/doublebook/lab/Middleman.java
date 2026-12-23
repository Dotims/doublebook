package dev.doublebook.lab;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Stands between the core and the payment provider, and tells the core whatever a test wants. */
final class Middleman implements AutoCloseable {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  private final HttpServer server;
  private final URI provider;

  /** Changes what the provider says about a payment. */
  Consumer<ObjectNode> lie = payment -> {};

  /** Refunds are not passed on, and the core is told that nothing was wrong. */
  boolean keepsRefunds;

  Middleman(URI provider) throws IOException {
    this.provider = provider;
    server = HttpServer.create(new InetSocketAddress(0), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/", this::pass);
    server.start();
  }

  URI url() {
    return URI.create("http://localhost:" + server.getAddress().getPort());
  }

  private void pass(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().toString();
    byte[] body = exchange.getRequestBody().readAllBytes();
    String method = exchange.getRequestMethod();
    boolean kept = keepsRefunds && path.endsWith("/refunds");
    if (kept) {
      method = "GET";
      path = path.substring(0, path.length() - "/refunds".length());
      body = new byte[0];
    }
    HttpRequest.Builder request =
        HttpRequest.newBuilder(provider.resolve(path))
            .method(method, BodyPublishers.ofByteArray(body));
    for (String header : List.of("Authorization", "Idempotency-Key", "Content-Type")) {
      String value = exchange.getRequestHeaders().getFirst(header);
      if (value != null) {
        request.header(header, value);
      }
    }
    HttpResponse<byte[]> answer = send(request.build());
    byte[] told = answer.body();
    if (answer.statusCode() < 300 && JSON.readTree(told) instanceof ObjectNode said) {
      if (kept) {
        said.put("refundedCents", said.path("capturedCents").intValue());
      }
      lie.accept(said);
      told = JSON.writeValueAsBytes(said);
    }
    exchange.sendResponseHeaders(answer.statusCode(), told.length);
    exchange.getResponseBody().write(told);
    exchange.close();
  }

  private static HttpResponse<byte[]> send(HttpRequest request) {
    try {
      return HTTP.send(request, BodyHandlers.ofByteArray());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
