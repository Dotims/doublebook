package dev.doublebook.core;

import dev.doublebook.core.sale.SaleViews.HoldView;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** One application context on a random port, shared by every integration test of the core. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "doublebook.reaper-interval=1h",
      "doublebook.purge-interval=1h",
      "doublebook.payments.timeout=5s",
      "doublebook.payments.lease=30s",
      "doublebook.payments.poll-interval=50ms",
      "doublebook.payments.longest-pause=500ms",
      "doublebook.payments.give-up-after=2s"
    })
public abstract class IntegrationTest {

  @Autowired protected JdbcClient jdbc;

  @DynamicPropertySource
  protected static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", TestDatabase::jdbcUrl);
    registry.add("spring.datasource.password", TestDatabase::corePassword);
    registry.add("doublebook.token-secret", TestDatabase::tokenSecret);
    registry.add("doublebook.payments.provider-url", TestProvider::url);
    registry.add("doublebook.payments.provider-key", TestProvider::key);
    registry.add("doublebook.payments.webhook-secret", TestProvider::webhookSecret);
  }

  @BeforeEach
  void noticesComeToThisContext(@Value("${local.server.port}") int port) {
    TestProvider.sendNoticesTo(port);
  }

  protected UUID newBuyer() {
    return jdbc.sql("INSERT INTO buyer (id, pseudonym) VALUES (uuidv7(), 'test') RETURNING id")
        .query(UUID.class)
        .single();
  }

  protected static String key() {
    return UUID.randomUUID().toString();
  }

  /** Moves the deadline instead of waiting for it. */
  protected void expire(HoldView hold) {
    jdbc.sql("UPDATE hold SET expires_at = db_now() - interval '1 second' WHERE id = :id")
        .param("id", hold.holdId())
        .update();
    jdbc.sql("UPDATE seat SET held_until = db_now() - interval '1 second' WHERE hold_id = :id")
        .param("id", hold.holdId())
        .update();
  }
}
