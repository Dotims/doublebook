package dev.doublebook.bench;

import dev.doublebook.core.CoreApplication;
import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.sale.GuardedSeatClaimer;
import dev.doublebook.core.sale.HoldService;
import dev.doublebook.core.sale.SeatClaimer;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** PostgreSQL, Redis and the core. Every strategy gets the same limits and an empty database. */
final class Rig implements AutoCloseable {

  static final int POOL = 16;
  static final String CONTROL = "broken";
  static final int HOLD_TTL_SECONDS = 3600;
  static final String POSTGRES_LIMITS = "2 CPU, 1 GB, shared_buffers 256 MB, fsync on";
  static final String REDIS_LIMITS = "1 CPU, 256 MB";

  private static final String CORE_PASSWORD = random();

  private final PostgreSQLContainer postgres;
  private final GenericContainer<?> redis;
  private final ConfigurableApplicationContext core;
  private final ConfigurableApplicationContext serializableCore;
  private final RedisGate gate;
  private final Catalog catalog;
  final JdbcClient admin;

  Rig(Path root) {
    postgres = startPostgres(root.resolve("deploy/postgres/init.sql"));
    redis = startRedis();
    core = startCore();
    serializableCore =
        startCore("--spring.datasource.hikari.transaction-isolation=TRANSACTION_SERIALIZABLE");
    gate =
        new RedisGate(
            "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379),
            Duration.ofSeconds(HOLD_TTL_SECONDS));
    catalog = core.getBean(Catalog.class);
    PGSimpleDataSource source = new PGSimpleDataSource();
    source.setUrl(postgres.getJdbcUrl());
    source.setUser(postgres.getUsername());
    source.setPassword(postgres.getPassword());
    admin = JdbcClient.create(source);
    admin.sql("CREATE EXTENSION pg_stat_statements").update();
    admin.sql("ALTER TABLE seat ADD COLUMN fence bigint NOT NULL DEFAULT 0").update();
    admin
        .sql(
            """
            CREATE TABLE bench_claim (
              event_id   bigint NOT NULL,
              seat_no    int NOT NULL,
              hold_id    uuid NOT NULL,
              held_until timestamptz NOT NULL,
              version    bigint NOT NULL DEFAULT 1,
              PRIMARY KEY (event_id, seat_no))
            """)
        .update();
    admin.sql("GRANT ALL ON bench_claim TO core_app").update();
  }

  List<Strategy> strategies() {
    JdbcClient jdbc = core.getBean(JdbcClient.class);
    JdbcClient serializable = serializableCore.getBean(JdbcClient.class);
    SeatClaimer production = core.getBean(GuardedSeatClaimer.class);
    return List.of(
        strategy("lock-and-guard", core, production::claim, false, Strategy.OPEN),
        strategy("look-first", core, production::claim, true, Strategy.OPEN),
        strategy("guard-only", core, Claimers.guardOnly(jdbc), false, Strategy.OPEN),
        strategy("lock-then-check", core, Claimers.lockThenCheck(jdbc), false, Strategy.OPEN),
        strategy("optimistic", core, Claimers.optimistic(jdbc), false, Strategy.OPEN),
        strategy("unique-row", core, Claimers.uniqueRow(jdbc), false, Strategy.OPEN),
        strategy(
            "serializable",
            serializableCore,
            Claimers.checkThenAct(serializable),
            false,
            Strategy.OPEN),
        strategy("redis-fenced", core, Claimers.fenced(jdbc), false, gate),
        strategy(CONTROL, core, Claimers.checkThenAct(jdbc), false, Strategy.OPEN));
  }

  private static Strategy strategy(
      String name,
      ConfigurableApplicationContext context,
      SwitchableClaimer.Claim claim,
      boolean refuseEarly,
      Strategy.Gate gate) {
    return new Strategy(
        name,
        context.getBean(HoldService.class),
        context.getBean(SwitchableClaimer.class),
        claim,
        refuseEarly,
        gate);
  }

  /** Empties every table, so no run inherits bloat or cached pages from the one before. */
  void reset() {
    admin
        .sql(
            """
            TRUNCATE event, seat, buyer, hold, purchase, payment, payment_step, ticket,
                     idempotency, domain_event, bench_claim
            """)
        .update();
    gate.clear();
  }

  long event(int seats) {
    long event = catalog.createEvent("bench", Catalog.Layout.single(seats), HOLD_TTL_SECONDS, 1000);
    admin.sql("ANALYZE seat").update();
    return event;
  }

  List<UUID> buyers(int count) {
    List<UUID> ids =
        admin
            .sql(
                """
                INSERT INTO buyer (id, pseudonym)
                SELECT uuidv7(), 'bench' FROM generate_series(1, :count)
                RETURNING id
                """)
            .param("count", count)
            .query(UUID.class)
            .list();
    return ids;
  }

  /** CPU time PostgreSQL and Redis have used so far. */
  double storeCpuMicros() throws IOException {
    return Machine.containerCpuMicros(postgres.getContainerId())
        + Machine.containerCpuMicros(redis.getContainerId());
  }

  /**
   * BEGIN travels with the next statement, and the extension does not count the COMMIT or ROLLBACK
   * that ends the transaction. So each BEGIN counted here stands for that last round trip.
   */
  long roundTrips() {
    return admin
        .sql(
            """
            SELECT COALESCE(sum(s.calls), 0)
              FROM pg_stat_statements s JOIN pg_roles r ON r.oid = s.userid
             WHERE r.rolname = 'core_app' AND s.query NOT IN ('COMMIT', 'ROLLBACK')
            """)
        .query(Long.class)
        .single();
  }

  long walBytes() {
    return admin
        .sql("SELECT CAST(pg_current_wal_insert_lsn() - '0/0'::pg_lsn AS bigint)")
        .query(Long.class)
        .single();
  }

  String versions() {
    return "PostgreSQL "
        + admin.sql("SHOW server_version").query(String.class).single()
        + ", Redis "
        + gate.version()
        + ", Java "
        + Runtime.version();
  }

  @Override
  public void close() {
    gate.close();
    core.close();
    serializableCore.close();
    redis.stop();
    postgres.stop();
  }

  private ConfigurableApplicationContext startCore(String... more) {
    String[] common = {
      "--spring.datasource.url=" + postgres.getJdbcUrl(),
      "--spring.datasource.password=" + CORE_PASSWORD,
      "--spring.datasource.hikari.maximum-pool-size=" + POOL,
      "--doublebook.token-secret=" + random(),
      "--doublebook.payments.provider-key=" + random(),
      "--doublebook.payments.webhook-secret=" + random(),
      "--doublebook.payments.poll-interval=1h",
      "--doublebook.reaper-interval=1h",
      "--doublebook.purge-interval=1h",
      "--server.port=0",
      "--spring.main.banner-mode=off",
      "--logging.level.root=WARN"
    };
    String[] args = new String[common.length + more.length];
    System.arraycopy(common, 0, args, 0, common.length);
    System.arraycopy(more, 0, args, common.length, more.length);
    return new SpringApplicationBuilder(CoreApplication.class, BenchConfiguration.class).run(args);
  }

  // The command replaces the module's default, which turns fsync off.
  private static PostgreSQLContainer startPostgres(Path init) {
    PostgreSQLContainer container =
        new PostgreSQLContainer("postgres:19")
            .withDatabaseName("doublebook")
            .withEnv("CORE_DB_PASSWORD", CORE_PASSWORD)
            .withEnv("AUDITOR_DB_PASSWORD", random())
            .withCopyFileToContainer(
                MountableFile.forHostPath(init), "/docker-entrypoint-initdb.d/01-init.sql")
            .withCommand(
                "postgres",
                "-c",
                "shared_preload_libraries=pg_stat_statements",
                "-c",
                "shared_buffers=256MB",
                "-c",
                "max_wal_size=4GB",
                "-c",
                "checkpoint_timeout=1h")
            .withCreateContainerCmdModifier(cmd ->
                cmd.withName("doublebook-bench-postgres")
                    .getHostConfig()
                    .withMemory(1024L * 1024 * 1024)
                    .withNanoCPUs(2_000_000_000L));
    container.setPortBindings(List.of("127.0.0.1:18433:5432"));
    container.start();
    return container;
  }

  private static GenericContainer<?> startRedis() {
    GenericContainer<?> container =
        new GenericContainer<>("redis:8-alpine")
            .withExposedPorts(6379)
            .withCreateContainerCmdModifier(cmd ->
                cmd.withName("doublebook-bench-redis")
                    .getHostConfig()
                    .withMemory(256L * 1024 * 1024)
                    .withNanoCPUs(1_000_000_000L));
    container.setPortBindings(List.of("127.0.0.1:18379:6379"));
    container.start();
    return container;
  }

  private static String random() {
    return (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", "");
  }
}
