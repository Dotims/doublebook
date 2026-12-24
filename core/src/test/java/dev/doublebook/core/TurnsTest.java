package dev.doublebook.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Whether the tool that shuffles statements finds the mistakes it is there for. */
class TurnsTest extends IntegrationTest {

  @Autowired DataSource dataSource;

  @BeforeEach
  void openTheAccount() {
    jdbc.sql("CREATE TABLE account (id int PRIMARY KEY, balance int)").update();
    jdbc.sql("INSERT INTO account VALUES (1, 0), (2, 0)").update();
  }

  @AfterEach
  void closeTheAccount() {
    jdbc.sql("DROP TABLE account").update();
  }

  @Test
  void updateIsLostInSomeOrdersAndTheSameSeedLosesItAgain() throws Exception {
    Set<Integer> balances = new TreeSet<>();
    for (int seed = 0; seed < 20; seed++) {
      int balance = balanceAfter(seed);
      assertThat(balanceAfter(seed)).as("seed " + seed).isEqualTo(balance);
      balances.add(balance);
    }

    assertThat(balances).containsExactly(1, 2);
  }

  private int balanceAfter(int seed) throws InterruptedException {
    jdbc.sql("UPDATE account SET balance = 0").update();
    Supplier<String> addOne =
        inTransaction(client -> {
          int balance =
              client.sql("SELECT balance FROM account WHERE id = 1").query(Integer.class).single();
          client.sql("UPDATE account SET balance = ? WHERE id = 1").param(balance + 1).update();
        });
    new Turns(jdbc, new Random(seed)).take(List.of(addOne, addOne));
    return jdbc.sql("SELECT balance FROM account WHERE id = 1").query(Integer.class).single();
  }

  @Test
  void deadlockIsFound() throws Exception {
    Supplier<String> forth =
        inTransaction(client -> List.of(1, 2).forEach(id -> touch(client, id)));
    Supplier<String> back = inTransaction(client -> List.of(2, 1).forEach(id -> touch(client, id)));

    StringBuilder answers = new StringBuilder();
    for (int seed = 0; seed < 10 && !answers.toString().contains("deadlock"); seed++) {
      answers.append(new Turns(jdbc, new Random(seed)).take(List.of(forth, back)).answers());
    }

    assertThat(answers).contains("deadlock detected");
  }

  private static void touch(JdbcClient client, int id) {
    client.sql("UPDATE account SET balance = balance + 1 WHERE id = ?").param(id).update();
  }

  private interface Work {
    void on(JdbcClient client);
  }

  private Supplier<String> inTransaction(Work work) {
    DataSource watched = Turns.watched(dataSource);
    TransactionTemplate tx = new TransactionTemplate(new JdbcTransactionManager(watched));
    return () ->
        tx.execute(status -> {
          work.on(JdbcClient.create(watched));
          return "ok";
        });
  }
}
