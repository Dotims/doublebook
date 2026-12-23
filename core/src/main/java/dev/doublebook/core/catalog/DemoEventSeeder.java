package dev.doublebook.core.catalog;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class DemoEventSeeder implements ApplicationRunner {

  private final Catalog catalog;

  DemoEventSeeder(Catalog catalog) {
    this.catalog = catalog;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (catalog.events().isEmpty()) {
      catalog.createEvent("Demo concert", Catalog.Layout.full(5, 25, 40), 120, 9000);
    }
  }
}
