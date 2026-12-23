package dev.doublebook.core.identity;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sessions")
class SessionController {

  private static final String[] ADJECTIVES = {
    "quiet", "brisk", "amber", "lucky", "mellow", "nimble", "rusty", "sunny", "tidy", "vivid"
  };
  private static final String[] ANIMALS = {
    "otter", "heron", "lynx", "finch", "badger", "marten", "plover", "newt", "bison", "wren"
  };

  private final JdbcClient jdbc;
  private final TokenService tokens;

  SessionController(JdbcClient jdbc, TokenService tokens) {
    this.jdbc = jdbc;
    this.tokens = tokens;
  }

  record Session(UUID buyerId, String pseudonym, String token, Instant expiresAt) {}

  /** No input is taken from the visitor, so no personal data can be stored. */
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Session create() {
    ThreadLocalRandom random = ThreadLocalRandom.current();
    String pseudonym =
        ADJECTIVES[random.nextInt(ADJECTIVES.length)]
            + "-"
            + ANIMALS[random.nextInt(ANIMALS.length)]
            + "-"
            + random.nextInt(1000, 10000);
    UUID buyerId =
        jdbc.sql("INSERT INTO buyer (id, pseudonym) VALUES (uuidv7(), :pseudonym) RETURNING id")
            .param("pseudonym", pseudonym)
            .query(UUID.class)
            .single();
    TokenService.Issued issued = tokens.issue(buyerId);
    return new Session(buyerId, pseudonym, issued.token(), issued.expiresAt());
  }
}
