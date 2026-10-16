package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.adapters.in.web.dto.ReversalRequest;
import dev.guillen.ledger.adapters.in.web.dto.TransactionResponse;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.transaction.TransactionService;
import dev.guillen.ledger.domain.transaction.TransactionId;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
// JSON only, as the contract says, decided before the handler runs: a 406 or 415 means
// nothing happened.
@RequestMapping(value = "/v1/transactions", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Transactions", description = "Posted transactions and their reversal")
class TransactionController {

  private final TransactionService transactions;
  private final Idempotency idempotency;

  TransactionController(TransactionService transactions, Idempotency idempotency) {
    this.transactions = transactions;
    this.idempotency = idempotency;
  }

  @GetMapping("/{id}")
  TransactionResponse getTransaction(@PathVariable UUID id, JwtAuthenticationToken authentication) {
    Caller caller = Callers.from(authentication);
    return TransactionResponse.from(
        transactions.get(caller, new TransactionId(id)), caller.operator());
  }

  @PostMapping(value = "/{id}/reversal", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ResponseEntity<TransactionResponse> reverseTransaction(
      @PathVariable UUID id,
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody ReversalRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        transactions.reverse(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            new TransactionId(id),
            body.reason());
    return MovementController.created(result, caller);
  }
}
