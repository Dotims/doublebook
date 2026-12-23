package dev.doublebook.bench;

import dev.doublebook.core.sale.SeatClaimer;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Other ways to do the one step the strategies differ in. Each runs in the core's transaction. */
final class Claimers {

  /** The seats changed between the read and the write. The caller starts over. */
  static final class StaleRead extends RuntimeException {}

  private record Seen(int seatNo, long version, boolean available) {}

  private static final String AVAILABLE =
      "(status = 'FREE' OR (status = 'HELD' AND held_until <= db_now()))";

  private static final String READ =
      """
      SELECT seat_no, version, %s AS available
        FROM seat
       WHERE event_id = :eventId AND seat_no IN (:seats)
       ORDER BY seat_no
      """
          .formatted(AVAILABLE);

  private static final String LOG =
      """
      INSERT INTO domain_event (type, event_id, seat_no, seat_version, hold_id, buyer_id, data)
      SELECT 'SEAT_HELD', :eventId, seat_no, version, :holdId, :buyerId,
             jsonb_build_object('deadline', CAST(:deadline AS timestamptz))
        FROM claimed
      """;

  private Claimers() {}

  /** One guarded UPDATE, without locking the rows in order first. */
  static SeatClaimer guardOnly(JdbcClient jdbc) {
    return (event, seats, hold, buyer, deadline) ->
        write(jdbc, "", "seat_no IN (:seats) AND " + AVAILABLE, event, seats, hold, buyer, deadline)
            .query(Integer.class)
            .list();
  }

  /** The textbook pessimistic lock: SELECT ... FOR UPDATE, decide in Java, write. */
  static SeatClaimer lockThenCheck(JdbcClient jdbc) {
    return (event, seats, hold, buyer, deadline) -> {
      List<Seen> seen = read(jdbc, READ + " FOR UPDATE", event, seats);
      return allAvailable(seen, seats)
          ? write(jdbc, "", "seat_no IN (:seats)", event, seats, hold, buyer, deadline)
              .query(Integer.class)
              .list()
          : available(seen);
    };
  }

  /** Reads versions without a lock and writes only if none of them has moved. */
  static SeatClaimer optimistic(JdbcClient jdbc) {
    return (event, seats, hold, buyer, deadline) -> {
      List<Seen> seen = read(jdbc, READ, event, seats);
      if (!allAvailable(seen, seats)) {
        return available(seen);
      }
      String unchanged =
          """
          (seat_no, version) IN (
            SELECT * FROM unnest(ARRAY[:seats]::int[], ARRAY[:versions]::bigint[]))
          """;
      List<Integer> claimed =
          write(jdbc, "", unchanged, event, seats, hold, buyer, deadline)
              .param("versions", seen.stream().map(Seen::version).toList())
              .query(Integer.class)
              .list();
      if (claimed.size() != seats.size()) {
        throw new StaleRead();
      }
      return claimed;
    };
  }

  /** Reads, then writes without any guard. Correct only if the isolation level makes it so. */
  static SeatClaimer checkThenAct(JdbcClient jdbc) {
    return (event, seats, hold, buyer, deadline) -> {
      List<Seen> seen = read(jdbc, READ, event, seats);
      return allAvailable(seen, seats)
          ? write(jdbc, "", "seat_no IN (:seats)", event, seats, hold, buyer, deadline)
              .query(Integer.class)
              .list()
          : available(seen);
    };
  }

  /** A row per claimed seat in its own table. The primary key decides who was first. */
  static SeatClaimer uniqueRow(JdbcClient jdbc) {
    return (event, seats, hold, buyer, deadline) ->
        jdbc.sql(
                """
                WITH claimed AS (
                  INSERT INTO bench_claim AS c (event_id, seat_no, hold_id, held_until)
                  SELECT :eventId, n, :holdId, CAST(:deadline AS timestamptz)
                    FROM unnest(ARRAY[:seats]::int[]) AS n
                   ORDER BY n
                  ON CONFLICT (event_id, seat_no) DO UPDATE
                     SET hold_id = excluded.hold_id, held_until = excluded.held_until,
                         version = c.version + 1
                   WHERE c.held_until <= db_now()
                  RETURNING seat_no, version
                ), logged AS (
                %s)
                SELECT seat_no FROM claimed ORDER BY seat_no
                """
                    .formatted(LOG))
            .param("eventId", event)
            .param("seats", seats)
            .param("holdId", hold)
            .param("buyerId", buyer)
            .param("deadline", deadline)
            .query(Integer.class)
            .list();
  }

  /** The guard plus a fencing token: a writer whose Redis lock was overtaken is turned away. */
  static SeatClaimer fenced(JdbcClient jdbc) {
    return (event, seats, hold, buyer, deadline) ->
        write(
                jdbc,
                ", fence = :fence",
                "seat_no IN (:seats) AND fence < :fence AND " + AVAILABLE,
                event,
                seats,
                hold,
                buyer,
                deadline)
            .param("fence", RedisGate.FENCE.get())
            .query(Integer.class)
            .list();
  }

  /** One read without a lock turns most losers away before anything is written. */
  static Strategy.Gate lookFirst(JdbcClient jdbc) {
    return (event, seats, claim) -> {
      List<Seen> seen = read(jdbc, READ, event, seats);
      if (allAvailable(seen, seats)) {
        return claim.get();
      }
      return Strategy.Answer.refused(
          seen.stream().filter(seat -> !seat.available()).map(Seen::seatNo).toList());
    };
  }

  private static JdbcClient.StatementSpec write(
      JdbcClient jdbc,
      String alsoSet,
      String condition,
      long event,
      List<Integer> seats,
      UUID hold,
      UUID buyer,
      OffsetDateTime deadline) {
    return jdbc.sql(
            """
            WITH claimed AS (
              UPDATE seat
                 SET status = 'HELD', hold_id = :holdId, held_until = :deadline, ticket_id = NULL,
                     version = version + 1 %s
               WHERE event_id = :eventId AND %s
              RETURNING seat_no, version
            ), logged AS (
            %s)
            SELECT seat_no FROM claimed ORDER BY seat_no
            """
                .formatted(alsoSet, condition, LOG))
        .param("eventId", event)
        .param("seats", seats)
        .param("holdId", hold)
        .param("buyerId", buyer)
        .param("deadline", deadline);
  }

  private static List<Seen> read(JdbcClient jdbc, String sql, long event, List<Integer> seats) {
    return jdbc.sql(sql).param("eventId", event).param("seats", seats).query(Seen.class).list();
  }

  private static boolean allAvailable(List<Seen> seen, List<Integer> seats) {
    return available(seen).size() == seats.size();
  }

  private static List<Integer> available(List<Seen> seen) {
    return seen.stream().filter(Seen::available).map(Seen::seatNo).toList();
  }
}
