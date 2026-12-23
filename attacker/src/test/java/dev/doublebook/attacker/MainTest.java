package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.doublebook.attacker.Scenarios.Outcome;
import dev.doublebook.attacker.Scenarios.Result;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

class MainTest {

  @Test
  void onlyARunWithoutGapsEndsWithZero() {
    var held = new Result("a", 1, "", Outcome.HELD);
    var unclear = new Result("b", 1, "", Outcome.UNCLEAR);
    var broken = new Result("c", 1, "", Outcome.BROKEN);

    assertThat(Main.exitCode(List.of(held), 0, true)).isZero();
    assertThat(Main.exitCode(List.of(held), 1, true)).isEqualTo(1);
    assertThat(Main.exitCode(List.of(held), 0, false)).isEqualTo(3);
    assertThat(Main.exitCode(List.of(held, unclear), 0, true)).isEqualTo(3);
    assertThat(Main.exitCode(List.of(held, unclear, broken), 0, false)).isEqualTo(1);
  }

  @Test
  void loopbackTargetsAreLocal() {
    assertThat(Main.isLocal(URI.create("http://localhost:18081"))).isTrue();
    assertThat(Main.isLocal(URI.create("http://127.0.0.1:18081"))).isTrue();
    assertThat(Main.isLocal(URI.create("http://[::1]:18081"))).isTrue();
  }

  @Test
  void otherHostsAndTargetsWithoutAHostAreNotLocal() {
    assertThat(Main.isLocal(URI.create("http://core:18081"))).isFalse();
    assertThat(Main.isLocal(URI.create("http://example.org"))).isFalse();
    assertThat(Main.isLocal(URI.create("localhost:18081"))).isFalse();
  }
}
