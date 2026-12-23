package dev.doublebook.auditor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The feed against a real PostgreSQL. The table has only the columns the feed reads. */
class EventFeedTest {

  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:19")
          .withCreateContainerCmdModifier(
              cmd -> cmd.getHostConfig().withMemory(512L * 1024 * 1024));

  private static PGSimpleDataSource dataSource;

  @BeforeAll
  static void startDatabase() throws SQLException {
    POSTGRES.start();
    dataSource = new PGSimpleDataSource();
    dataSource.setUrl(POSTGRES.getJdbcUrl());
    dataSource.setUser(POSTGRES.getUsername());
    dataSource.setPassword(POSTGRES.getPassword());
    execute(
        """
        CREATE TABLE domain_event (
          id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
          txid         xid8 NOT NULL DEFAULT pg_current_xact_id(),
          type         text NOT NULL,
          event_id     bigint NOT NULL,
          seat_no      int NOT NULL,
          seat_version bigint NOT NULL,
          hold_id      uuid,
          ticket_id    uuid,
          buyer_id     uuid,
          occurred_at  timestamptz NOT NULL DEFAULT clock_timestamp(),
          data         jsonb NOT NULL DEFAULT '{}'
        )
        """);
  }

  @AfterAll
  static void stopDatabase() {
    POSTGRES.stop();
  }

  @BeforeEach
  void emptyTable() throws SQLException {
    execute("TRUNCATE domain_event");
  }

  @Test
  void eventThatCommitsLateIsStillDeliveredInOrder() throws SQLException {
    EventFeed feed = new EventFeed(JdbcClient.create(dataSource));
    try (Connection early = dataSource.getConnection()) {
      early.setAutoCommit(false);
      insert(early, 1);
      insert(2);

      assertThat(feed.poll()).isEmpty();

      early.commit();
    }

    assertThat(feed.poll()).extracting(SeatEvent::seatNo).containsExactly(1, 2);
  }

  @Test
  void committedEventBehindAnOpenTransactionCountsAsLag() throws Exception {
    EventFeed feed = new EventFeed(JdbcClient.create(dataSource));
    try (Connection open = dataSource.getConnection()) {
      open.setAutoCommit(false);
      try (Statement statement = open.createStatement()) {
        statement.execute("SELECT pg_current_xact_id()");
      }
      insert(1);
      Thread.sleep(50);

      assertThat(feed.poll()).isEmpty();
      assertThat(feed.lag()).isGreaterThanOrEqualTo(Duration.ofMillis(50));

      open.commit();
    }

    assertThat(feed.poll()).hasSize(1);
    assertThat(feed.lag()).isEqualTo(Duration.ZERO);
  }

  @Test
  void nothingHeldBackMeansNoLag() throws SQLException {
    EventFeed feed = new EventFeed(JdbcClient.create(dataSource));
    insert(1);

    assertThat(feed.poll()).hasSize(1);
    assertThat(feed.lag()).isEqualTo(Duration.ZERO);
  }

  @Test
  void batchIsReadAgainWhenTheLagQueryFails() throws SQLException {
    FailingOnce failing = new FailingOnce(dataSource, "min(occurred_at)");
    EventFeed feed = new EventFeed(JdbcClient.create(failing));
    insert(1);
    failing.arm();

    assertThatThrownBy(feed::poll).isInstanceOf(DataAccessException.class);

    assertThat(feed.poll()).extracting(SeatEvent::seatNo).containsExactly(1);
  }

  private static void insert(int seatNo) throws SQLException {
    try (Connection connection = dataSource.getConnection()) {
      insert(connection, seatNo);
    }
  }

  /** Once armed, fails the next statement that contains the marker. */
  private static final class FailingOnce extends DelegatingDataSource {

    private final String marker;
    private final AtomicBoolean armed = new AtomicBoolean();

    FailingOnce(DataSource target, String marker) {
      super(target);
      this.marker = marker;
    }

    void arm() {
      armed.set(true);
    }

    @Override
    public Connection getConnection() throws SQLException {
      Connection real = super.getConnection();
      return (Connection)
          Proxy.newProxyInstance(
              EventFeedTest.class.getClassLoader(),
              new Class<?>[] {Connection.class},
              (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")
                    && ((String) args[0]).contains(marker)
                    && armed.compareAndSet(true, false)) {
                  throw new SQLException("injected failure");
                }
                try {
                  return method.invoke(real, args);
                } catch (InvocationTargetException e) {
                  throw e.getCause();
                }
              });
    }
  }

  private static void insert(Connection connection, int seatNo) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(
          "INSERT INTO domain_event (type, event_id, seat_no, seat_version) VALUES ('SEAT_HELD', 1, "
              + seatNo
              + ", 1)");
    }
  }

  private static void execute(String sql) throws SQLException {
    try (Connection connection = dataSource.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
