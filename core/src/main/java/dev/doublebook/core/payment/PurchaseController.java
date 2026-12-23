package dev.doublebook.core.payment;

import dev.doublebook.core.api.ApiException;
import dev.doublebook.core.identity.Buyer;
import dev.doublebook.core.sale.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class PurchaseController {

  private final CheckoutService checkouts;
  private final PurchaseQueries queries;

  PurchaseController(CheckoutService checkouts, PurchaseQueries queries) {
    this.checkouts = checkouts;
    this.queries = queries;
  }

  /**
   * @param card a test card of the payment provider. It decides how the provider behaves
   */
  record CheckoutRequest(@NotNull @Pattern(regexp = "[a-z]{2,20}") String card) {}

  @PostMapping("/holds/{holdId}/checkout")
  ResponseEntity<PurchaseView> checkout(
      Buyer buyer,
      @PathVariable UUID holdId,
      @RequestHeader(Idempotency.KEY_HEADER) String key,
      @Valid @RequestBody CheckoutRequest request) {
    return checkouts.checkout(buyer.id(), holdId, request.card(), key).toResponse();
  }

  @GetMapping("/purchases/{purchaseId}")
  PurchaseView purchase(Buyer buyer, @PathVariable UUID purchaseId) {
    return queries
        .purchase(purchaseId, buyer.id())
        .orElseThrow(
            () -> new ApiException(HttpStatus.NOT_FOUND, "PURCHASE_NOT_FOUND", "No such purchase"));
  }
}
