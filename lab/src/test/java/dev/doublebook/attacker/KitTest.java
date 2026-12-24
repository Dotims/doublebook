package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.Scenarios.Result;
import dev.doublebook.lab.RealDatabase;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ConfigurableApplicationContext;

/** The attack kit against a real core and the broken one. It must tell them apart as well. */
@Timeout(180)
class KitTest {

  @Test
  void honestSaleWithstandsEveryAttack() throws Exception {
    List<Result> results = new ArrayList<>();
    try (ConfigurableApplicationContext core = new RealDatabase().openSale(false)) {
      for (Attack attack : Attack.kit(client(core), 40)) {
        results.add(attack.run());
      }
    }

    assertThat(results)
        .allSatisfy(
            result -> assertThat(result.outcome()).as(result.toString()).isEqualTo(Outcome.HELD));
  }

  @ParameterizedTest
  @ValueSource(strings = {"race-one-seat", "random-crowd"})
  void brokenSaleIsFoundOut(String name) throws Exception {
    try (ConfigurableApplicationContext core = new RealDatabase().openSale(true)) {
      Attack attack =
          Attack.kit(client(core), 100).stream()
              .filter(each -> each.name().equals(name))
              .findFirst()
              .orElseThrow();

      Result result = attack.run();

      assertThat(result.outcome()).as(result.toString()).isEqualTo(Outcome.BROKEN);
    }
  }

  private static Api client(ConfigurableApplicationContext core) {
    String port = core.getEnvironment().getRequiredProperty("local.server.port");
    return new Api(URI.create("http://localhost:" + port));
  }
}
