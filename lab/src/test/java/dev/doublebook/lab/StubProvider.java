package dev.doublebook.lab;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** A payment provider that is only a ledger, so a test can write anything into it. */
final class StubProvider implements AutoCloseable {

  static final String KEY = "audit-key";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final HttpServer server;
  private final List<Map<String, Object>> entries = new ArrayList<>();
  private String ledger = UUID.randomUUID().toString();

  /** Entries that exist and are not shown yet. */
  int hidden;

  boolean down;

  Clock clock = Clock.systemUTC();

  /** Runs once, after a page has been read and before it is sent. */
  Runnable meanwhile = () -> {};

  StubProvider() throws IOException {
    server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/v1/ledger",
        exchange -> {
          boolean known =
              ("Bearer " + KEY).equals(exchange.getRequestHeaders().getFirst("Authorization"));
          int after = Integer.parseInt(exchange.getRequestURI().getQuery().split("=")[1]);
          byte[] page = page(after);
          Runnable once = meanwhile;
          meanwhile = () -> {};
          once.run();
          exchange.sendResponseHeaders(down ? 503 : known ? 200 : 401, page.length);
          exchange.getResponseBody().write(page);
          exchange.close();
        });
    server.setExecutor(Thread::startVirtualThread);
    server.start();
  }

  String url() {
    return "http://localhost:" + server.getAddress().getPort();
  }

  void write(String type, UUID purchase, long event, int cents) {
    write(type, purchase.toString(), event, cents, "EUR");
  }

  /** The payment has the name of its purchase. A real provider would choose another one. */
  synchronized void write(String type, String reference, long event, int cents, String currency) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("seq", entries.size() + 1);
    entry.put("at", clock.instant());
    entry.put("type", type);
    entry.put("payment", "pay_" + reference);
    entry.put("reference", reference);
    entry.put("event", event);
    entry.put("amountCents", cents);
    entry.put("currency", currency);
    entries.add(entry);
  }

  synchronized int size() {
    return entries.size();
  }

  /** What a crash of the provider without a backup would do. */
  synchronized void lose(int newest) {
    entries.subList(entries.size() - newest, entries.size()).clear();
  }

  synchronized void beginNewLedger() {
    entries.clear();
    ledger = UUID.randomUUID().toString();
  }

  private synchronized byte[] page(int after) {
    int shown = entries.size() - hidden;
    List<Map<String, Object>> page =
        entries.subList(Math.min(after, shown), Math.min(after + 2, shown));
    return JSON.writeValueAsBytes(Map.of("ledger", ledger, "last", shown, "entries", page));
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
