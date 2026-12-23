package dev.doublebook.bench;

import io.lettuce.core.RedisClient;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * A lock per seat in Redis, taken before the database transaction starts. After a sale the lock
 * stays for the lifetime of the hold, so everyone else is turned away without touching PostgreSQL.
 */
final class RedisGate implements Strategy.Gate, AutoCloseable {

  static final ScopedValue<Long> FENCE = ScopedValue.newInstance();

  /** Returns a new fencing token, or minus a bit mask of the seats that are already locked. */
  private static final String ACQUIRE =
      """
      local taken = 0
      for i = 1, #KEYS - 1 do
        if redis.call('EXISTS', KEYS[i]) == 1 then taken = taken + 2 ^ (i - 1) end
      end
      if taken > 0 then return -taken end
      for i = 1, #KEYS - 1 do redis.call('SET', KEYS[i], ARGV[1], 'PX', ARGV[2]) end
      return redis.call('INCR', KEYS[#KEYS])
      """;

  private static final String RELEASE =
      """
      for i = 1, #KEYS do
        if redis.call('GET', KEYS[i]) == ARGV[1] then redis.call('DEL', KEYS[i]) end
      end
      return 0
      """;

  private final RedisClient client;
  private final StatefulRedisConnection<String, String> connection;
  private final String acquire;
  private final String release;
  private final Duration ttl;

  RedisGate(String uri, Duration ttl) {
    this.client = RedisClient.create(uri);
    this.connection = client.connect();
    this.acquire = connection.sync().scriptLoad(ACQUIRE);
    this.release = connection.sync().scriptLoad(RELEASE);
    this.ttl = ttl;
  }

  /** Runs the claim only if every seat could be locked. */
  @Override
  public Strategy.Answer hold(long event, List<Integer> seats, Supplier<Strategy.Answer> claim) {
    String owner = UUID.randomUUID().toString();
    List<String> keys = new ArrayList<>();
    seats.forEach(seat -> keys.add("seat:" + event + ":" + seat));
    String[] locks = keys.toArray(String[]::new);
    keys.add("fence");
    Long token =
        connection
            .sync()
            .evalsha(
                acquire,
                ScriptOutputType.INTEGER,
                keys.toArray(String[]::new),
                owner,
                Long.toString(ttl.toMillis()));
    if (token < 0) {
      List<Integer> taken = new ArrayList<>();
      for (int i = 0; i < seats.size(); i++) {
        if ((-token & 1L << i) != 0) {
          taken.add(seats.get(i));
        }
      }
      return Strategy.Answer.refused(taken);
    }
    Strategy.Answer answer = Strategy.Answer.refused(seats);
    try {
      answer = ScopedValue.where(FENCE, token).call(claim::get);
      return answer;
    } finally {
      if (!answer.held()) {
        connection.sync().<Long>evalsha(release, ScriptOutputType.INTEGER, locks, owner);
      }
    }
  }

  void clear() {
    connection.sync().flushall();
    connection.sync().scriptLoad(ACQUIRE);
    connection.sync().scriptLoad(RELEASE);
  }

  String version() {
    return connection
        .sync()
        .info("server")
        .lines()
        .filter(line -> line.startsWith("redis_version:"))
        .map(line -> line.substring("redis_version:".length()))
        .findFirst()
        .orElse("unknown");
  }

  @Override
  public void close() {
    connection.close();
    client.shutdown();
  }
}
