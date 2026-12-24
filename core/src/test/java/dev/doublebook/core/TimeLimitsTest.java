package dev.doublebook.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Requests give up on the database after a while. Migrations may take as long as they need. */
class TimeLimitsTest extends IntegrationTest {

  @Autowired DataSource requests;
  @Autowired Flyway flyway;

  @Test
  void requestsDoNotWaitForTheDatabaseWithoutEnd() throws SQLException {
    assertThat(limits(requests)).containsExactly("5s", "7s", "10000");
  }

  @Test
  void migrationsHaveNoTimeLimit() throws SQLException {
    assertThat(limits(flyway.getConfiguration().getDataSource())).containsExactly("0", "0", "0");
  }

  /** An idle transaction, the wait for a lock, and the driver's wait for an answer. */
  private static List<String> limits(DataSource source) throws SQLException {
    try (Connection connection = source.getConnection();
        Statement statement = connection.createStatement()) {
      return List.of(
          show(statement, "idle_in_transaction_session_timeout"),
          show(statement, "lock_timeout"),
          String.valueOf(connection.getNetworkTimeout()));
    }
  }

  private static String show(Statement statement, String setting) throws SQLException {
    try (ResultSet row = statement.executeQuery("SHOW " + setting)) {
      row.next();
      return row.getString(1);
    }
  }
}
