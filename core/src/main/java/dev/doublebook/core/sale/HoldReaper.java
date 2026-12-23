package dev.doublebook.core.sale;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Frees expired holds nobody competed for. Safety never waits for this job. */
@Component
class HoldReaper {

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final SeatFreer freer;

  HoldReaper(JdbcClient jdbc, TransactionTemplate tx, SeatFreer freer) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.freer = freer;
  }

  @Scheduled(fixedDelayString = "${doublebook.reaper-interval}")
  void reap() {
    List<UUID> expired =
        jdbc.sql(
                """
                SELECT id FROM hold
                 WHERE status = 'ACTIVE' AND expires_at <= db_now()
                 ORDER BY expires_at
                 LIMIT 500
                """)
            .query(UUID.class)
            .list();
    // One transaction per hold keeps every transaction's seat locks in ascending order.
    expired.forEach(this::expire);
  }

  private void expire(UUID holdId) {
    tx.executeWithoutResult(status ->
        jdbc.sql(
                """
                UPDATE hold SET status = 'EXPIRED', ended_at = db_now()
                 WHERE id = (SELECT id FROM hold
                              WHERE id = :holdId AND status = 'ACTIVE'
                                AND expires_at <= db_now()
                                FOR UPDATE SKIP LOCKED)
                RETURNING buyer_id
                """)
            .param("holdId", holdId)
            .query(UUID.class)
            .optional()
            .ifPresent(buyerId -> freer.free(holdId, buyerId, "EXPIRED")));
  }
}
