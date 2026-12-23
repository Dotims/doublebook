package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class BotTest {

  /** Nobody listens on port 1. A sale that does not answer is down, it has not been broken. */
  @Test
  @Timeout(30)
  void outageIsNotABreak() throws Exception {
    URI nobody = URI.create("http://127.0.0.1:1");
    Bot bot = new Bot(new Scenarios(new Api(nobody, nobody)), 1);
    Thread attacks = Thread.ofVirtual().start(bot);
    while (bot.report().unclear() < 8) {
      Thread.sleep(20);
    }
    attacks.interrupt();
    attacks.join();

    assertThat(bot.report().broken()).isZero();
    assertThat(bot.report().runs()).isZero();
  }
}
