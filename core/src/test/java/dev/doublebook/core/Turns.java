package dev.doublebook.core;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.postgresql.PGConnection;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Lets several pieces of work use the database at the same time, but only one statement runs at a
 * time, and a random generator picks whose. A mistake that needs a certain order of statements is
 * found this way, and it is found again with the same seed.
 */
public final class Turns {

  /**
   * @param answers what came of each piece of work, in the order in which they were given
   * @param trace who did what, one statement after the other
   * @param waits how often somebody could not go on, because somebody else had a lock
   */
  public record Result(List<String> answers, List<String> trace, int waits) {}

  private enum State {
    BUSY,
    READY,
    DONE
  }

  private static final ThreadLocal<Worker> WORKER = new ThreadLocal<>();
  private static final Duration PATIENCE = Duration.ofSeconds(20);

  private final JdbcClient observer;
  private final Random random;
  private int moves;
  private int waits;

  public Turns(JdbcClient observer, Random random) {
    this.observer = observer;
    this.random = random;
  }

  /** The work has to use a data source that is {@link #watched}. */
  public Result take(List<Supplier<String>> work) throws InterruptedException {
    List<Worker> workers = new ArrayList<>();
    for (Supplier<String> each : work) {
      workers.add(new Worker(workers.size() + 1, each));
    }
    workers.forEach(Thread::startVirtualThread);

    List<String> trace = new ArrayList<>();
    for (List<Worker> ready = ready(workers); !ready.isEmpty(); ready = ready(workers)) {
      Worker next = ready.get(random.nextInt(ready.size()));
      trace.add(next.number + ": " + next.statement);
      next.go();
    }
    return new Result(workers.stream().map(worker -> worker.answer).toList(), trace, waits);
  }

  /** Comes back when everybody is about to do something, waits for a lock or has finished. */
  private synchronized List<Worker> ready(List<Worker> workers) throws InterruptedException {
    Instant giveUp = Instant.now().plus(PATIENCE);
    boolean quiet = false;
    while (Instant.now().isBefore(giveUp)) {
      List<Integer> busy = new ArrayList<>();
      List<Worker> ready = new ArrayList<>();
      for (Worker worker : workers) {
        switch (worker.state) {
          case BUSY -> busy.add(worker.backend);
          case READY -> ready.add(worker);
          case DONE -> {}
        }
      }
      if (busy.isEmpty()) {
        return ready;
      }
      // If nobody is ready, they wait for each other, and the database will end that.
      if (quiet && !ready.isEmpty() && waitForALock(busy)) {
        waits++;
        return ready;
      }
      int before = moves;
      wait(1);
      quiet = moves == before;
    }
    throw new IllegalStateException("Nobody can go on");
  }

  private boolean waitForALock(List<Integer> backends) {
    return observer
        .sql("SELECT count(DISTINCT pid) = :all FROM pg_locks WHERE NOT granted AND pid IN (:pids)")
        .param("all", backends.size())
        .param("pids", backends)
        .query(Boolean.class)
        .single();
  }

  private final class Worker implements Runnable {

    private final int number;
    private final Supplier<String> work;
    private State state = State.BUSY;
    private int backend;
    private String statement;
    private String answer;

    Worker(int number, Supplier<String> work) {
      this.number = number;
      this.work = work;
    }

    @Override
    public void run() {
      WORKER.set(this);
      String result;
      try {
        result = work.get();
      } catch (RuntimeException e) {
        result = e.toString();
      }
      synchronized (Turns.this) {
        answer = result;
        state = State.DONE;
        moves++;
        Turns.this.notifyAll();
      }
    }

    void uses(Connection connection) throws SQLException {
      synchronized (Turns.this) {
        backend = connection.unwrap(PGConnection.class).getBackendPID();
      }
    }

    void awaitTurn(String next) throws InterruptedException {
      synchronized (Turns.this) {
        statement = next.strip().replaceAll("\\s+", " ");
        state = State.READY;
        moves++;
        Turns.this.notifyAll();
        while (state == State.READY) {
          Turns.this.wait();
        }
      }
    }

    void go() {
      synchronized (Turns.this) {
        state = State.BUSY;
        Turns.this.notifyAll();
      }
    }
  }

  /** The same data source, but work that takes turns stops before every statement and commit. */
  public static DataSource watched(DataSource source) {
    return proxy(
        DataSource.class,
        (proxy, method, args) -> {
          Object result = method.invoke(source, args);
          Worker worker = WORKER.get();
          return result instanceof Connection connection && worker != null
              ? watched(connection, worker)
              : result;
        });
  }

  private static Connection watched(Connection connection, Worker worker) throws SQLException {
    worker.uses(connection);
    return proxy(
        Connection.class,
        (proxy, method, args) -> {
          boolean end = method.getName().equals("commit") || method.getName().equals("rollback");
          if (end && args == null) {
            worker.awaitTurn(method.getName());
          }
          Object result = method.invoke(connection, args);
          return result instanceof PreparedStatement statement
              ? watched(statement, (String) args[0], worker)
              : result;
        });
  }

  private static PreparedStatement watched(PreparedStatement statement, String sql, Worker worker) {
    return proxy(
        PreparedStatement.class,
        (proxy, method, args) -> {
          if (method.getName().startsWith("execute")) {
            worker.awaitTurn(sql);
          }
          return method.invoke(statement, args);
        });
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    InvocationHandler honest =
        (proxy, method, args) -> {
          try {
            return handler.invoke(proxy, method, args);
          } catch (InvocationTargetException e) {
            throw e.getCause();
          }
        };
    return type.cast(
        Proxy.newProxyInstance(Turns.class.getClassLoader(), new Class<?>[] {type}, honest));
  }
}
