package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.Scenarios.Outcome;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BotTest {

  /** Nobody listens on port 1. A sale that does not answer is down, it has not been broken. */
  @Test
  @Timeout(120)
  void outageIsNotABreak() throws Exception {
    URI nobody = URI.create("http://127.0.0.1:1");
    List<Attack> kit = Attack.kit(new Api(nobody), 2);
    Bot bot = new Bot(kit, 1);
    Thread attacks = Thread.ofVirtual().start(bot);
    while (bot.report().latest().size() < kit.size()) {
      Thread.sleep(20);
    }
    attacks.interrupt();
    attacks.join();

    assertThat(bot.report().latest())
        .allSatisfy(result -> assertThat(result.outcome()).isEqualTo(Outcome.UNCLEAR));
    assertThat(bot.report().broken()).isZero();
    assertThat(bot.report().runs()).isZero();
  }
}
