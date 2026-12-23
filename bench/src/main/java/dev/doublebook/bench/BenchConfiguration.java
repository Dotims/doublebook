package dev.doublebook.bench;

import dev.doublebook.core.catalog.Catalog;
import dev.doublebook.core.sale.GuardedSeatClaimer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration(proxyBeanMethods = false)
class BenchConfiguration {

  @Bean
  @Primary
  SwitchableClaimer switchableClaimer(GuardedSeatClaimer production, Catalog catalog) {
    return new SwitchableClaimer(production, catalog);
  }
}
