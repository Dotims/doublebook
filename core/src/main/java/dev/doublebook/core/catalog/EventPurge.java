package dev.doublebook.core.catalog;

import dev.doublebook.core.CoreProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes old events with everything that belongs to them, and then buyers who have nothing left.
 */
@Component
class EventPurge {

  private static final int EVENTS_PER_RUN = 200;

  private final JdbcClient jdbc;
  private final CoreProperties properties;

  EventPurge(JdbcClient jdbc, CoreProperties properties) {
    this.jdbc = jdbc;
    this.properties = properties;
  }

  @Scheduled(fixedDelayString = "${doublebook.purge-interval}")
  void purge() {
    // The extra minute in both statements covers requests that were already on their way.
    jdbc.sql(
            """
            WITH old AS (
              SELECT id FROM event
               WHERE closes_at + make_interval(secs => max_ttl_s + 60) <= db_now()
                 AND NOT EXISTS (SELECT FROM purchase
                                  WHERE event_id = event.id
                                    AND status IN ('PENDING', 'REFUND_PENDING'))
               ORDER BY id
               LIMIT :limit
                 FOR UPDATE SKIP LOCKED
            ), sales AS (SELECT id FROM purchase WHERE event_id IN (SELECT id FROM old)
            ), steps AS (DELETE FROM payment_step WHERE purchase_id IN (SELECT id FROM sales)
            ), payments AS (DELETE FROM payment WHERE purchase_id IN (SELECT id FROM sales)
            ), tickets AS (DELETE FROM ticket WHERE event_id IN (SELECT id FROM old)
            ), purchases AS (DELETE FROM purchase WHERE event_id IN (SELECT id FROM old)
            ), holds AS (DELETE FROM hold WHERE event_id IN (SELECT id FROM old)
            ), seats AS (DELETE FROM seat WHERE event_id IN (SELECT id FROM old)
            ), events AS (DELETE FROM domain_event WHERE event_id IN (SELECT id FROM old))
            DELETE FROM event WHERE id IN (SELECT id FROM old)
            """)
        .param("limit", EVENTS_PER_RUN)
        .update();
    jdbc.sql(
            """
            WITH gone AS (
              DELETE FROM buyer
               WHERE created_at < db_now() - make_interval(secs => :tokenSeconds + 60)
                 AND NOT EXISTS (SELECT FROM hold WHERE hold.buyer_id = buyer.id)
              RETURNING id
            )
            DELETE FROM idempotency WHERE buyer_id IN (SELECT id FROM gone)
            """)
        .param("tokenSeconds", properties.tokenTtl().toSeconds())
        .update();
  }
}
