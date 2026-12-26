package dev.doublebook.core.catalog;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Keeps a public sale open. When one closes, the next one opens. */
@Component
class DemoSale {

  private static final long LOCK_ID = 18081;

  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final Catalog catalog;

  DemoSale(JdbcClient jdbc, TransactionTemplate tx, Catalog catalog) {
    this.jdbc = jdbc;
    this.tx = tx;
    this.catalog = catalog;
  }

  @Scheduled(fixedDelayString = "${doublebook.purge-interval}")
  void openIfNoneIsOpen() {
    tx.executeWithoutResult(status -> {
      // 2 instances of the core must not open 2 sales.
      jdbc.sql("SELECT pg_advisory_xact_lock(:id)").param("id", LOCK_ID).query().listOfRows();
      if (!catalog.hasOpenSale()) {
        catalog.createEvent("The Quiet Engines", Catalog.Layout.full(5, 25, 40), 120, 9000);
      }
    });
  }
}
