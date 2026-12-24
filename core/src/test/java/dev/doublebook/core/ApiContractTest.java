package dev.doublebook.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.doublebook.contract.Contract;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.identity.TokenService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The public contract as a client sees it: status codes, headers and error codes over HTTP. */
class ApiContractTest extends IntegrationTest {

  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private record Reply(int status, JsonNode body, HttpHeaders headers) {
    String code() {
      return status + " " + body.path("code").asString("");
    }
  }

  private static final String BASE64URL =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

  @Value("${local.server.port}")
  int port;

  @Autowired TokenService tokens;
  @Autowired Catalog catalog;
  @Autowired DataSource database;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping routes;

  @Test
  void sessionTakesNoInputAndReturnsAGeneratedPseudonym() throws Exception {
    Reply session = call("POST", "/api/v1/sessions", null, null, "{\"name\":\"someone\"}");

    assertThat(session.status()).isEqualTo(201);
    assertThat(session.body().path("pseudonym").asString()).matches("[a-z]+-[a-z]+-\\d{4}");
    assertThat(session.body().path("token").asString()).contains(".");
  }

  @Test
  void visitorHoldsAndBuysASeat() throws Exception {
    String token = session();
    long event = arena(4);

    Reply hold = call("POST", holdsOf(event), token, key(), "{\"seats\":[2]}");
    String holdId = hold.body().path("holdId").asString();
    Reply purchase =
        call("POST", "/api/v1/holds/" + holdId + "/checkout", token, key(), "{\"card\":\"ok\"}");
    Reply seats = call("GET", "/api/v1/events/" + event + "/seats", null, null, null);
    Reply tickets = call("GET", "/api/v1/tickets", token, null, null);
    Reply holdAgain = call("GET", "/api/v1/holds/" + holdId, token, null, null);

    assertThat(hold.status()).isEqualTo(201);
    assertThat(hold.body().path("purchaseId").isNull()).isTrue();
    assertThat(holdAgain.body().path("purchaseId")).isEqualTo(purchase.body().path("purchaseId"));
    assertThat(hold.headers().firstValue("Idempotent-Replay")).isEmpty();
    assertThat(purchase.status()).isEqualTo(201);
    assertThat(purchase.body().path("status").asString()).isEqualTo("PAID");
    assertThat(purchase.body().path("tickets").size()).isEqualTo(1);
    assertThat(seats.body().size()).isEqualTo(4);
    assertThat(seats.body().get(1).path("status").asString()).isEqualTo("SOLD");
    assertThat(tickets.body().size()).isEqualTo(1);
  }

  @Test
  void repeatedRequestIsAnsweredFromTheFirstOne() throws Exception {
    String token = session();
    long event = arena(4);
    String key = key();

    Reply first = call("POST", holdsOf(event), token, key, "{\"seats\":[1]}");
    Reply again = call("POST", holdsOf(event), token, key, "{\"seats\":[1]}");
    Reply changed = call("POST", holdsOf(event), token, key, "{\"seats\":[3]}");

    assertThat(first.status()).isEqualTo(201);
    assertThat(again.status()).isEqualTo(200);
    assertThat(again.headers().firstValue("Idempotent-Replay")).contains("true");
    assertThat(again.body().path("holdId").asString())
        .isEqualTo(first.body().path("holdId").asString());
    assertThat(changed.code()).isEqualTo("422 IDEMPOTENCY_KEY_REUSED");
  }

  /** The seat's row is locked for longer than the core waits, as if the database had stopped. */
  @Test
  void requestWithoutAnAnswerFromTheDatabaseCanBeRepeated() throws Exception {
    String token = session();
    long event = arena(4);
    String key = key();

    Reply first;
    try (Connection other =
            DriverManager.getConnection(
                TestDatabase.jdbcUrl(), "core_app", TestDatabase.corePassword());
        Statement statement = other.createStatement()) {
      other.setAutoCommit(false);
      statement.execute("SELECT 1 FROM seat WHERE event_id = " + event + " FOR UPDATE");
      first = call("POST", holdsOf(event), token, key, "{\"seats\":[1]}");
    }
    Reply again = call("POST", holdsOf(event), token, key, "{\"seats\":[1]}");

    assertThat(first.code()).isEqualTo("503 UNAVAILABLE");
    assertThat(first.headers().firstValue("Retry-After")).contains("1");
    assertThat(again.status()).isEqualTo(201);
  }

  /** A transaction whose connection was lost keeps its locks until the database ends it. */
  @Test
  void seatLockedByAnAbandonedTransactionIsFreeAgainInTime() throws Exception {
    String token = session();
    long event = arena(4);

    Connection abandoned = database.getConnection();
    try (Statement statement = abandoned.createStatement()) {
      abandoned.setAutoCommit(false);
      statement.execute("SELECT 1 FROM seat WHERE event_id = " + event + " FOR UPDATE");

      Reply hold = call("POST", holdsOf(event), token, key(), "{\"seats\":[1]}");

      assertThat(hold.status()).isEqualTo(201);
    } finally {
      // The database has closed it, so it may not go back to the pool.
      database.unwrap(HikariDataSource.class).evictConnection(abandoned);
    }
  }

  @Test
  void missingOrDamagedTokenGets401() throws Exception {
    String token = session();
    int dot = token.indexOf('.');
    char first = token.charAt(dot + 1);
    String damaged =
        token.substring(0, dot + 1) + (first == 'A' ? 'B' : 'A') + token.substring(dot + 2);

    assertThat(call("GET", "/api/v1/tickets", null, null, null).code())
        .isEqualTo("401 UNAUTHORIZED");
    assertThat(call("GET", "/api/v1/tickets", "not-a-token", null, null).code())
        .isEqualTo("401 UNAUTHORIZED");
    assertThat(call("GET", "/api/v1/tickets", damaged, null, null).code())
        .isEqualTo("401 UNAUTHORIZED");
    assertThat(call("GET", "/api/v1/tickets", token, null, null).status()).isEqualTo(200);
  }

  @Test
  void tokenHasOnlyOneValidSpelling() throws Exception {
    String token = session();
    // The last character of each part carries 2 bits that a base64 decoder ignores.
    String payloadChanged = withNextLetter(token, token.indexOf('.') - 1);
    String signatureChanged = withNextLetter(token, token.length() - 1);

    assertThat(List.of(payloadChanged, signatureChanged, token + "="))
        .allSatisfy(altered ->
            assertThat(call("GET", "/api/v1/tickets", altered, null, null).code())
                .isEqualTo("401 UNAUTHORIZED"));
  }

  @Test
  void tokenOfABuyerWhoIsGoneGets401() throws Exception {
    String token = tokens.issue(UUID.randomUUID()).token();
    long event = arena(4);

    assertThat(call("POST", holdsOf(event), token, key(), "{\"seats\":[1]}").code())
        .isEqualTo("401 UNAUTHORIZED");
  }

  @Test
  void bodyFarLargerThanAnyValidOneIsRefused() throws Exception {
    String token = session();
    long event = arena(4);
    String body = "{\"seats\":[1],\"note\":\"" + "x".repeat(100_000) + "\"}";

    assertThat(call("POST", holdsOf(event), token, key(), body).code())
        .isEqualTo("400 INVALID_REQUEST");
  }

  /** The auditor reads the same requests. If one had 2 meanings, it could accuse the core. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"seats\":[1],\"seats\":[2]}",
        "{\"seats\":[1]} {\"seats\":[2]}",
        "{\"seats\":[\"1\"]}",
        "{\"seats\":[1.9]}",
        "{\"seats\":[true]}"
      })
  void bodyWithMoreThanOneReadingIsRefused(String body) throws Exception {
    assertThat(call("POST", holdsOf(arena(4)), session(), key(), body).code())
        .isEqualTo("400 INVALID_REQUEST");
  }

  @Test
  void eventNumberHasOneSpelling() throws Exception {
    long event = arena(4);
    String spelledInHex = holdsOf(event).replace("/" + event + "/", "/0x%x/".formatted(event));

    assertThat(call("POST", spelledInHex, session(), key(), "{\"seats\":[1]}").status())
        .isEqualTo(404);
  }

  @Test
  void arenaHasALimit() throws Exception {
    String json = "{\"seats\":1,\"holdTtlSeconds\":60}";
    long full =
        jdbc.sql(
                """
                INSERT INTO event (name, seat_count, hold_ttl_s, pay_ttl_s, max_ttl_s, cool_ttl_s,
                                   arena, closes_at)
                VALUES ('Arena', 50000, 60, 90, 150, 30, true, db_now())
                RETURNING id
                """)
            .query(Long.class)
            .single();

    assertThat(call("POST", "/api/v1/arena/events", null, null, json).code())
        .isEqualTo("429 ARENA_FULL");

    jdbc.sql("DELETE FROM event WHERE id = :id").param("id", full).update();
    assertThat(call("POST", "/api/v1/arena/events", null, null, json).status()).isEqualTo(201);
  }

  @Test
  void loserLearnsWhereTheRequestWasRefusedAndHowLongEachPhaseTook() throws Exception {
    String holds = holdsOf(arena(4));
    String loserToken = session();
    Instant before = Instant.now();

    Reply winner = call("POST", holds, session(), key(), "{\"seats\":[1]}");
    Reply loser = call("POST", holds, loserToken, key(), "{\"seats\":[1]}");

    String timing = winner.headers().firstValue("Server-Timing").orElseThrow();
    assertThat(timing)
        .matches(
            "start;desc=.+, look;dur=.+, connection;dur=.+, write;dur=.+, lock;dur=.+,"
                + " claim;dur=.+, end;dur=.+");
    assertThat(Instant.parse(timing.substring(12, timing.indexOf("\", look"))))
        .isBetween(before, Instant.now());
    assertThat(loser.code()).isEqualTo("409 SEATS_TAKEN");
    assertThat(loser.body().path("refusedBy").asString()).isEqualTo("look");
    assertThat(loser.headers().firstValue("Server-Timing").orElseThrow())
        .matches("start;desc=\"[^\"]+\", look;dur=[0-9.]+");
  }

  @Test
  void layoutDescribesTheSectionsAndMayBeCached() throws Exception {
    long event = catalog.createEvent("hall", Catalog.Layout.full(2, 3, 4), 60, 5000);

    Reply layout = call("GET", "/api/v1/events/" + event + "/layout", null, null, null);

    assertThat(layout.body().toString())
        .isEqualTo(
            """
            [{"name":"A","firstSeat":1,"rows":3,"cols":4,"priceCents":7000},\
            {"name":"B","firstSeat":13,"rows":3,"cols":4,"priceCents":5000}]\
            """);
    assertThat(layout.headers().firstValue("Cache-Control").orElseThrow()).contains("immutable");
  }

  @Test
  void errorsAreProblemDocumentsWithACode() throws Exception {
    String owner = session();
    String other = session();
    long event = arena(4);
    String holds = holdsOf(event);
    String holdId =
        call("POST", holds, owner, key(), "{\"seats\":[1]}").body().path("holdId").asString();

    Reply taken = call("POST", holds, other, key(), "{\"seats\":[1,2]}");

    assertThat(taken.code()).isEqualTo("409 SEATS_TAKEN");
    assertThat(taken.body().path("taken").get(0).asInt()).isEqualTo(1);
    assertThat(taken.headers().firstValue("Content-Type"))
        .hasValueSatisfying(type -> assertThat(type).startsWith("application/problem+json"));
    assertThat(call("POST", holds, owner, key(), "{\"seats\":[2]}").code())
        .isEqualTo("409 HOLD_LIMIT");
    assertThat(call("POST", holds, other, null, "{\"seats\":[2]}").code())
        .isEqualTo("400 INVALID_REQUEST");
    assertThat(call("POST", holds, other, key(), "{\"seats\":[1,2,3,4,5]}").code())
        .isEqualTo("400 INVALID_REQUEST");
    assertThat(call("POST", holds, other, key(), "{\"seats\":[null]}").code())
        .isEqualTo("400 INVALID_REQUEST");
    assertThat(call("POST", holds, other, key(), "{\"seats\":").code())
        .isEqualTo("400 INVALID_REQUEST");
    assertThat(call("POST", holds, other, key(), "{\"seats\":[99]}").code())
        .isEqualTo("404 SEAT_NOT_FOUND");
    assertThat(call("POST", holdsOf(999_999), other, key(), "{\"seats\":[1]}").code())
        .isEqualTo("404 EVENT_NOT_FOUND");
    assertThat(
            call("POST", "/api/v1/holds/" + holdId + "/checkout", other, key(), "{\"card\":\"ok\"}")
                .code())
        .isEqualTo("404 HOLD_NOT_FOUND");
    assertThat(call("DELETE", "/api/v1/holds/" + holdId, other, null, null).code())
        .isEqualTo("404 HOLD_NOT_FOUND");
    assertThat(call("GET", "/api/v1/holds/not-a-uuid", owner, null, null).code())
        .isEqualTo("400 INVALID_REQUEST");
    assertThat(call("DELETE", "/api/v1/holds/" + holdId, owner, null, null).status())
        .isEqualTo(204);
  }

  /** The edge answers the rest: the attacks, the live map and what the auditor says. */
  @Test
  void everyAddressIsDescribedAndNothingElseIs() {
    Set<String> served = new TreeSet<>();
    routes
        .getHandlerMethods()
        .keySet()
        .forEach(route -> {
          for (RequestMethod method : route.getMethodsCondition().getMethods()) {
            for (String address : route.getPatternValues()) {
              served.add(method + " " + address.replaceAll(":[^}]+}", "}"));
            }
          }
        });
    Set<String> described = Contract.requests();
    described.removeIf(request -> request.matches(".*/(attacks|audit|live|openapi).*"));

    assertThat(served)
        .filteredOn(route -> route.contains("/api/"))
        .containsExactlyElementsOf(described);
  }

  /** Spring answers these by itself, before any code of the sale has seen them. */
  @Test
  void requestThatNobodyExpectsIsRefusedLikeEveryOther() throws Exception {
    String arena = "/api/v1/arena/events";
    HttpRequest form =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + arena))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("{\"seats\":4,\"holdTtlSeconds\":60}"))
            .build();

    assertThat(send(form).code()).isEqualTo("415 NOT_JSON");
    assertThat(call("GET", "/api/v1/nothing", null, null, null).code()).isEqualTo("404 NOT_FOUND");
    assertThat(call("GET", "/api/v1/events/one", null, null, null).code())
        .isEqualTo("404 NOT_FOUND");
    assertThat(call("PUT", "/api/v1/events", null, null, null).code())
        .isEqualTo("405 METHOD_NOT_ALLOWED");
    assertThat(call("GET", "/api/v1/events/99999999999999999999", null, null, null).code())
        .isEqualTo("400 INVALID_REQUEST");
  }

  private static String withNextLetter(String token, int at) {
    char next = BASE64URL.charAt(BASE64URL.indexOf(token.charAt(at)) + 1);
    return token.substring(0, at) + next + token.substring(at + 1);
  }

  private String session() throws Exception {
    return call("POST", "/api/v1/sessions", null, null, null).body().path("token").asString();
  }

  private long arena(int seats) throws Exception {
    String json = "{\"seats\":" + seats + ",\"holdTtlSeconds\":60}";
    return call("POST", "/api/v1/arena/events", null, null, json).body().path("id").asLong();
  }

  private static String holdsOf(long event) {
    return "/api/v1/events/" + event + "/holds";
  }

  private Reply call(String method, String path, String token, String key, String json)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    if (token != null) {
      request.header("Authorization", "Bearer " + token);
    }
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    if (json != null) {
      request.header("Content-Type", "application/json");
    }
    request.method(
        method,
        json == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(json));
    return send(request.build());
  }

  private static Reply send(HttpRequest request) throws Exception {
    HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    Contract.check(request.method(), request.uri().getRawPath(), response);
    String text = response.body();
    JsonNode body = text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text);
    return new Reply(response.statusCode(), body, response.headers());
  }
}
