package dev.doublebook.attacker;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;

class MainTest {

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
