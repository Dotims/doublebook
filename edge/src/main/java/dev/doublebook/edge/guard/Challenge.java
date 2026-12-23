package dev.doublebook.edge.guard;

import java.util.Map;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

/** The kill switch. It is served on the management port, which is never public. */
@Component
@Endpoint(id = "challenge")
public class Challenge {

  private volatile boolean paused;

  public boolean paused() {
    return paused;
  }

  @ReadOperation
  public Map<String, Boolean> state() {
    return Map.of("paused", paused);
  }

  @WriteOperation
  public Map<String, Boolean> set(boolean paused) {
    this.paused = paused;
    return state();
  }
}
