package dev.doublebook.core.sale;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.identity.Buyer;
import dev.doublebook.core.sale.SaleViews.HoldView;
import dev.doublebook.core.sale.SaleViews.TicketView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class SaleController {

  private final HoldService holds;
  private final SaleQueries queries;

  SaleController(HoldService holds, SaleQueries queries) {
    this.holds = holds;
    this.queries = queries;
  }

  record HoldRequest(
      @NotEmpty @Size(max = HoldService.MAX_SEATS_PER_HOLD) List<@NotNull Integer> seats) {}

  @PostMapping("/events/{eventId:\\d+}/holds")
  ResponseEntity<HoldView> hold(
      Buyer buyer,
      @PathVariable long eventId,
      @RequestHeader(Idempotency.KEY_HEADER) String key,
      @Valid @RequestBody HoldRequest request) {
    return holds.create(buyer.id(), eventId, request.seats(), key).toResponse();
  }

  @GetMapping("/holds/{holdId}")
  HoldView hold(Buyer buyer, @PathVariable UUID holdId) {
    return queries
        .hold(holdId, buyer.id())
        .orElseThrow(
            () -> new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "No such hold"));
  }

  @DeleteMapping("/holds/{holdId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void release(Buyer buyer, @PathVariable UUID holdId) {
    holds.release(buyer.id(), holdId);
  }

  @GetMapping("/tickets")
  List<TicketView> tickets(Buyer buyer) {
    return queries.tickets(buyer.id());
  }
}
