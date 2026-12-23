package dev.doublebook.auditor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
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

  private static final int PAGE = 100;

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
        CREATE TABLE event (id bigint PRIMARY KEY, max_ttl_s int, cool_ttl_s int);
        INSERT INTO event VALUES (1, 300, 60);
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
    EventFeed feed = new EventFeed(JdbcClient.create(dataSource), PAGE);
    try (Connection early = dataSource.getConnection()) {
      early.setAutoCommit(false);
      insert(early, 1);
      insert(2);

      assertThat(read(feed)).isEmpty();

      early.commit();
    }

    assertThat(read(feed)).extracting(SeatEvent::seatNo).containsExactly(1, 2);
  }

  @Test
  void eventCarriesTheRulesOfItsSaleForAsLongAsThereIsOne() throws SQLException {
    insert(1);
    execute(
        "INSERT INTO domain_event (type, event_id, seat_no, seat_version)"
            + " VALUES ('SEAT_HELD', 2, 1, 1)");

    assertThat(read(new EventFeed(JdbcClient.create(dataSource), PAGE)))
        .extracting(SeatEvent::eventId, SeatEvent::maxLife, SeatEvent::coolDown)
        .containsExactly(
            tuple(1L, Duration.ofSeconds(300), Duration.ofSeconds(60)), tuple(2L, null, null));
  }

  @Test
  void committedEventBehindAnOpenTransactionCountsAsLag() throws Exception {
    EventFeed feed = new EventFeed(JdbcClient.create(dataSource), PAGE);
    try (Connection open = dataSource.getConnection()) {
      open.setAutoCommit(false);
      try (Statement statement = open.createStatement()) {
        statement.execute("SELECT pg_current_xact_id()");
      }
      insert(1);
      Thread.sleep(50);

      assertThat(read(feed)).isEmpty();
      assertThat(feed.lag()).isGreaterThanOrEqualTo(Duration.ofMillis(50));

      open.commit();
    }

    assertThat(read(feed)).hasSize(1);
    assertThat(feed.lag()).isEqualTo(Duration.ZERO);
  }

  @Test
  void nothingHeldBackMeansNoLag() throws SQLException {
    EventFeed feed = new EventFeed(JdbcClient.create(dataSource), PAGE);
    insert(1);

    assertThat(read(feed)).hasSize(1);
    assertThat(feed.lag()).isEqualTo(Duration.ZERO);
  }

  @Test
  void longHistoryIsReadInPages() throws SQLException {
    insertInOneTransaction(1, 10);
    insertInOneTransaction(11, 25);
    List<Integer> pages = new ArrayList<>();
    List<SeatEvent> events = new ArrayList<>();

    new EventFeed(JdbcClient.create(dataSource), 4)
        .poll(page -> {
          pages.add(page.size());
          events.addAll(page);
        });

    assertThat(pages).containsExactly(4, 4, 4, 4, 4, 4, 1);
    assertThat(events)
        .extracting(SeatEvent::seatNo)
        .containsExactlyElementsOf(IntStream.rangeClosed(1, 25).boxed().toList());
  }

  @Test
  void failedPollGoesOnAfterTheLastPageItPassedOn() throws SQLException {
    insertInOneTransaction(1, 10);
    FailingOnce failing = new FailingOnce(dataSource, "FROM domain_event");
    EventFeed feed = new EventFeed(JdbcClient.create(failing), 4);
    List<SeatEvent> events = new ArrayList<>();

    assertThatThrownBy(() ->
            feed.poll(page -> {
              events.addAll(page);
              failing.arm();
            }))
        .isInstanceOf(DataAccessException.class);
    assertThat(events).hasSize(4);
    feed.poll(events::addAll);

    assertThat(events)
        .extracting(SeatEvent::seatNo)
        .containsExactlyElementsOf(IntStream.rangeClosed(1, 10).boxed().toList());
  }

  private static List<SeatEvent> read(EventFeed feed) {
    List<SeatEvent> events = new ArrayList<>();
    feed.poll(events::addAll);
    return events;
  }

  private static void insertInOneTransaction(int firstSeat, int lastSeat) throws SQLException {
    execute(
        "INSERT INTO domain_event (type, event_id, seat_no, seat_version)"
            + " SELECT 'SEAT_HELD', 1, n, 1 FROM generate_series(%d, %d) AS n ORDER BY n"
                .formatted(firstSeat, lastSeat));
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
          "INSERT INTO domain_event (type, event_id, seat_no, seat_version) VALUES ('SEAT_HELD', 1,"
              + " "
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
