package dev.doublebook.core.catalog;

import dev.doublebook.core.CoreProperties;
import dev.doublebook.core.api.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class CatalogController {

  private final Catalog catalog;
  private final CoreProperties properties;

  CatalogController(Catalog catalog, CoreProperties properties) {
    this.catalog = catalog;
    this.properties = properties;
  }

  @GetMapping("/events")
  List<Catalog.EventInfo> events() {
    return catalog.events();
  }

  @GetMapping("/events/{eventId:\\d+}")
  Catalog.EventInfo event(@PathVariable long eventId) {
    return catalog
        .event(eventId)
        .orElseThrow(
            () -> new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "No such event"));
  }

  @GetMapping("/events/{eventId:\\d+}/seats")
  List<Catalog.SeatInfo> seats(@PathVariable long eventId) {
    event(eventId);
    return catalog.seats(eventId);
  }

  @GetMapping("/events/{eventId:\\d+}/layout")
  ResponseEntity<List<Catalog.Section>> layout(@PathVariable long eventId) {
    event(eventId);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic().immutable())
        .body(catalog.layout(eventId));
  }

  record ArenaRequest(@Min(1) @Max(400) int seats, @Min(1) @Max(600) int holdTtlSeconds) {}

  /** Attack runs get their own event, so they never depend on the state of a real sale. */
  @PostMapping("/arena/events")
  @ResponseStatus(HttpStatus.CREATED)
  Catalog.EventInfo arena(@Valid @RequestBody ArenaRequest request) {
    if (!properties.arenaEnabled()) {
      throw new ApiException(HttpStatus.NOT_FOUND, "ARENA_DISABLED", "Arena is disabled");
    }
    return catalog
        .createArena(request.seats(), request.holdTtlSeconds())
        .map(this::event)
        .orElseThrow(() ->
            new ApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                "ARENA_FULL",
                "Too many arena events exist. Old ones are deleted, so try again in a few"
                    + " minutes"));
  }
}
