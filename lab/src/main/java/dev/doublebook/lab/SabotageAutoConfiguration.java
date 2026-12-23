package dev.doublebook.lab;

import dev.doublebook.core.sale.SeatClaimer;
import dev.doublebook.core.sale.SeatExtender;
import dev.doublebook.core.sale.SeatSeller;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Replaces the guarded sale path with check-then-act code when doublebook.sabotage=true. */
@AutoConfiguration
@ConditionalOnProperty(name = "doublebook.sabotage", havingValue = "true")
public class SabotageAutoConfiguration {

  @Bean
  @Primary
  SeatClaimer naiveSeatClaimer(JdbcClient jdbc) {
    return new NaiveSeatClaimer(jdbc);
  }

  @Bean
  @Primary
  SeatExtender naiveSeatExtender(JdbcClient jdbc) {
    return new NaiveSeatExtender(jdbc);
  }

  @Bean
  @Primary
  SeatSeller naiveSeatSeller(JdbcClient jdbc) {
    return new NaiveSeatSeller(jdbc);
  }

  /** Without this the unique index would still stop the second ticket. */
  @Bean
  ApplicationRunner dropBackstop(JdbcClient jdbc) {
    return args -> jdbc.sql("DROP INDEX IF EXISTS ticket_one_valid_per_seat").update();
  }
}
