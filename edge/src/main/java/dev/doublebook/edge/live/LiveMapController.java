package dev.doublebook.edge.live;

import dev.doublebook.edge.EdgeProperties;
import dev.doublebook.edge.Problems;
import dev.doublebook.edge.guard.Addresses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Server-sent events: one snapshot, then only the seats that change. */
@RestController
class LiveMapController {

  private static final Logger log = LoggerFactory.getLogger(LiveMapController.class);

  private final LiveMaps maps;
  private final EdgeProperties.Live limits;
  private final Semaphore free;
  private final ConcurrentMap<String, Integer> perAddress = new ConcurrentHashMap<>();

  LiveMapController(LiveMaps maps, EdgeProperties properties) {
    this.maps = maps;
    this.limits = properties.live();
    this.free = new Semaphore(limits.streams());
  }

  @GetMapping("/api/v1/events/{eventId:\\d+}/live")
  void live(@PathVariable long eventId, HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    String address = Addresses.of(request);
    int open = perAddress.merge(address, 1, Integer::sum);
    boolean admitted = open <= limits.streamsPerAddress() && free.tryAcquire();
    try {
      if (admitted) {
        stream(eventId, response);
      } else {
        Problems.write(
            response,
            HttpStatus.TOO_MANY_REQUESTS,
            "TOO_MANY_STREAMS",
            "Too many live maps are open");
      }
    } finally {
      if (admitted) {
        free.release();
      }
      perAddress.computeIfPresent(address, (key, count) -> count == 1 ? null : count - 1);
    }
  }

  private void stream(long eventId, HttpServletResponse response) throws IOException {
    Stream stream = new Stream();
    SeatView view = null;
    try {
      view = maps.open(eventId, stream);
      if (view == null) {
        Problems.write(response, HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "No such event");
        return;
      }
      response.setContentType("text/event-stream;charset=UTF-8");
      response.setHeader("Cache-Control", "no-store");
      response.setHeader("X-Accel-Buffering", "no");
      stream.writeTo(response.getOutputStream(), limits.heartbeat());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      log.debug("No live map for event {}", eventId, e);
      Problems.write(
          response,
          HttpStatus.SERVICE_UNAVAILABLE,
          "LIVE_MAP_UNAVAILABLE",
          "The live map is not available right now");
    } finally {
      if (view != null) {
        view.close(stream);
      }
    }
  }
}
