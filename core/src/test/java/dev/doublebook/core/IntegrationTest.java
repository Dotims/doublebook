package dev.doublebook.core;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** One application context on a random port, shared by every integration test of the core. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "doublebook.reaper-interval=1h")
public abstract class IntegrationTest {

  @DynamicPropertySource
  protected static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", TestDatabase::jdbcUrl);
    registry.add("spring.datasource.password", TestDatabase::corePassword);
    registry.add("doublebook.token-secret", TestDatabase::tokenSecret);
  }
}
