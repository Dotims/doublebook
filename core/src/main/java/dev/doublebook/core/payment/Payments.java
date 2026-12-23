package dev.doublebook.core.payment;

import java.sql.Types;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The tables about money, and who works on which payment. */
@Repository
class Payments {

  /**
   * A payment that somebody has just taken on.
   *
   * @param overdue the hold has ended, so the money is no longer wanted
   * @param givenUp the hold ended so long ago that no lost request can still be on its way
   */
  record Task(
      UUID purchaseId,
      long eventId,
      int amountCents,
      String status,
      String card,
      String providerId,
      OffsetDateTime deadline,
      boolean overdue,
      boolean givenUp,
      int tries,
      int wakes) {}

  /** Everything that is known about the money of a purchase, from all answers so far. */
  record Money(int capturedCents, int refundedCents) {}

  private static final String TAKE =
      """
      WITH due AS MATERIALIZED (%s)
      UPDATE payment p
         SET next_try_at = db_now() + make_interval(secs => :lease), tries = tries + 1
        FROM due, purchase u JOIN hold h ON h.id = u.hold_id
       WHERE p.purchase_id = due.purchase_id AND u.id = due.purchase_id
      RETURNING u.id AS purchase_id, u.event_id, u.amount_cents, u.status, p.card, p.provider_id,
                h.expires_at AS deadline,
                h.status <> 'ACTIVE' OR h.expires_at <= db_now() AS overdue,
                h.expires_at <= db_now() - make_interval(secs => :giveUp) AS given_up,
                p.tries, p.wakes
      """;

  private final JdbcClient jdbc;
  private final PaymentProperties properties;

  Payments(JdbcClient jdbc, PaymentProperties properties) {
    this.jdbc = jdbc;
    this.properties = properties;
  }

  /** Nobody else takes it on before the lease ends, so the caller can make the first try. */
  void open(UUID purchaseId, String card, int cents) {
    jdbc.sql(
            """
            INSERT INTO payment (purchase_id, card, next_try_at)
            VALUES (:id, :card, db_now() + make_interval(secs => :lease))
            """)
        .param("id", purchaseId)
        .param("card", card)
        .param("lease", seconds(properties.lease()))
        .update();
    note(purchaseId, "PENDING", cents);
  }

  Optional<Task> take(UUID purchaseId) {
    return jdbc.sql(TAKE.formatted("SELECT CAST(:id AS uuid) AS purchase_id"))
        .param("id", purchaseId)
        .param("lease", seconds(properties.lease()))
        .param("giveUp", seconds(properties.giveUpAfter()))
        .query(Task.class)
        .optional();
  }

  List<Task> takeDue(int limit) {
    String due =
        """
        SELECT purchase_id FROM payment
         WHERE next_try_at <= db_now()
         ORDER BY next_try_at
         LIMIT :limit
           FOR UPDATE SKIP LOCKED
        """;
    return jdbc.sql(TAKE.formatted(due))
        .param("limit", limit)
        .param("lease", seconds(properties.lease()))
        .param("giveUp", seconds(properties.giveUpAfter()))
        .query(Task.class)
        .list();
  }

  /** An answer that arrives late cannot take anything back. */
  Money add(UUID purchaseId, Facts facts) {
    return jdbc.sql(
            """
            UPDATE payment
               SET provider_id = COALESCE(:providerId, provider_id),
                   captured_cents = GREATEST(captured_cents, :captured),
                   refunded_cents = GREATEST(refunded_cents, :refunded)
             WHERE purchase_id = :id
            RETURNING captured_cents, refunded_cents
            """)
        .param("id", purchaseId)
        .param("providerId", facts.id(), Types.VARCHAR)
        .param("captured", facts.capturedCents())
        .param("refunded", facts.refundedCents())
        .query(Money.class)
        .single();
  }

  /** The last word belongs to a notice or to a worker who came after this one. */
  void tryAgain(Task task, Duration pause) {
    jdbc.sql(
            """
            UPDATE payment p
               SET next_try_at = LEAST(db_now() + make_interval(secs => :pause),
                                       CASE WHEN h.expires_at > db_now() THEN h.expires_at END)
              FROM purchase u JOIN hold h ON h.id = u.hold_id
             WHERE u.id = p.purchase_id
               AND p.purchase_id = :id AND p.tries = :tries AND p.wakes = :wakes
            """)
        .param("id", task.purchaseId())
        .param("pause", seconds(pause))
        .param("tries", task.tries())
        .param("wakes", task.wakes())
        .update();
  }

  void finish(Task task) {
    jdbc.sql(
            """
            UPDATE payment SET next_try_at = NULL
             WHERE purchase_id = :id AND tries = :tries AND wakes = :wakes
            """)
        .param("id", task.purchaseId())
        .param("tries", task.tries())
        .param("wakes", task.wakes())
        .update();
  }

  void note(UUID purchaseId, String what, Integer cents) {
    note(purchaseId, what, what, cents, null);
  }

  /** What became of a request to the provider. */
  void note(Task task, String what, Integer cents) {
    note(task.purchaseId(), what, what, cents, task.tries());
  }

  /** Returns how often this has happened, or nothing if there is no such purchase. */
  Optional<Integer> note(UUID purchaseId, String key, String what, Integer cents, Integer request) {
    return jdbc.sql(
            """
            INSERT INTO payment_step (purchase_id, key, what, cents, request)
            SELECT id, :key, :what, :cents, :request FROM purchase WHERE id = :id
            ON CONFLICT (purchase_id, key) DO UPDATE SET times = payment_step.times + 1
            RETURNING times
            """)
        .param("id", purchaseId)
        .param("key", key)
        .param("what", what)
        .param("cents", cents, Types.INTEGER)
        .param("request", request, Types.INTEGER)
        .query(Integer.class)
        .optional();
  }

  /** Has the provider asked again right away, unless the purchase has nothing left to learn. */
  void wake(UUID purchaseId, boolean moneyWasTaken) {
    jdbc.sql(
            """
            UPDATE payment p SET next_try_at = db_now(), wakes = wakes + 1
              FROM purchase u
             WHERE u.id = p.purchase_id AND u.id = :id
               AND (u.status IN ('PENDING', 'REFUND_PENDING')
                    OR (u.status = 'FAILED' AND :moneyWasTaken))
            """)
        .param("id", purchaseId)
        .param("moneyWasTaken", moneyWasTaken)
        .update();
  }

  private static double seconds(Duration duration) {
    return duration.toMillis() / 1000.0;
  }
}
