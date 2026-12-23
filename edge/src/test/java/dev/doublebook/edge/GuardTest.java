package dev.doublebook.edge;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** Every visitor in these tests comes from a loopback address of their own. */
@TestPropertySource(properties = "doublebook.edge.limit.burst=5")
@DirtiesContext
class GuardTest extends EdgeTest {

  private static final String OURS = "our-own-attacker";

  @Test
  void addressThatAsksTooOftenIsSlowedDownAndTheOthersAreNot() throws Exception {
    CORE_ANSWERS.put("/api/v1/events", json(200, "[]"));

    assertThat(ask("127.0.0.2", "/api/v1/events", null, 12))
        .startsWith(200, 200, 200, 200, 200)
        .contains(429);
    assertThat(ask("127.0.0.3", "/api/v1/events", null, 1)).containsExactly(200);
  }

  @Test
  void ourAttackerPassesTheLimitAndAGuessedKeyDoesNot() throws Exception {
    CORE_ANSWERS.put("/api/v1/events", json(200, "[]"));

    assertThat(ask("127.0.0.4", "/api/v1/events", OURS, 12)).containsOnly(200);
    assertThat(ask("127.0.0.5", "/api/v1/events", "guessed", 12)).contains(429);
  }

  @Test
  void anotherSpellingOfThePathIsCountedToo() throws Exception {
    assertThat(ask("127.0.0.6", "/%61pi/v1/events", null, 12)).contains(429);
    assertThat(ask("127.0.0.7", "//api/v1/events", null, 12)).contains(429);
  }

  @Test
  void pausedChallengeTakesNoWritesAndStaysReadable() throws Exception {
    CORE_ANSWERS.put("/api/v1/events", json(200, "[]"));
    pause(true);
    try {
      HttpRequest.Builder write =
          request("/api/v1/sessions").header("X-Attack-Key", OURS).POST(BodyPublishers.noBody());
      assertThat(send(write).body()).contains("CHALLENGE_PAUSED");
      assertThat(ask("127.0.0.8", "/api/v1/events", OURS, 1)).containsExactly(200);
      assertThat(CORE_SAW).extracting(Seen::method).doesNotContain("POST");
    } finally {
      pause(false);
    }
  }

  private List<Integer> ask(String from, String path, String attackKey, int times)
      throws Exception {
    List<Integer> statuses = new ArrayList<>();
    try (HttpClient visitor =
        HttpClient.newBuilder().localAddress(InetAddress.getByName(from)).build()) {
      for (int i = 0; i < times; i++) {
        HttpRequest.Builder request = request(path);
        if (attackKey != null) {
          request.header("X-Attack-Key", attackKey);
        }
        statuses.add(visitor.send(request.build(), BodyHandlers.discarding()).statusCode());
      }
    }
    return statuses;
  }

  private void pause(boolean paused) throws Exception {
    URI challenge = URI.create("http://127.0.0.1:" + managementPort + "/actuator/challenge");
    HttpRequest.Builder request =
        HttpRequest.newBuilder(challenge)
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString("{\"paused\":" + paused + "}"));
    assertThat(send(request).statusCode()).isEqualTo(200);
  }
}
