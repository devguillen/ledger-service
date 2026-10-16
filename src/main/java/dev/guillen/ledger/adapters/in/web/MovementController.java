package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.adapters.in.web.dto.DepositRequest;
import dev.guillen.ledger.adapters.in.web.dto.TransactionResponse;
import dev.guillen.ledger.adapters.in.web.dto.TransferRequest;
import dev.guillen.ledger.adapters.in.web.dto.WithdrawalRequest;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.idempotency.IdempotentResult;
import dev.guillen.ledger.application.movement.MovementService;
import dev.guillen.ledger.application.transaction.TransactionDetails;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.AccountId;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
// JSON only, as the contract says, decided before the handler runs: a 406 or 415 means
// nothing happened.
@RequestMapping(value = "/v1", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Money movements", description = "Deposits, withdrawals and transfers")
class MovementController {

  private final MovementService movements;
  private final Idempotency idempotency;

  MovementController(MovementService movements, Idempotency idempotency) {
    this.movements = movements;
    this.idempotency = idempotency;
  }

  @PostMapping(value = "/deposits", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ResponseEntity<TransactionResponse> deposit(
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody DepositRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        movements.deposit(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            new AccountId(body.accountId()),
            money(body.amount(), body.currency()),
            body.description());
    return created(result, caller);
  }

  @PostMapping(value = "/withdrawals", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ResponseEntity<TransactionResponse> withdraw(
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody WithdrawalRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        movements.withdraw(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            new AccountId(body.accountId()),
            money(body.amount(), body.currency()),
            body.description());
    return created(result, caller);
  }

  @PostMapping(value = "/transfers", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ResponseEntity<TransactionResponse> transfer(
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody TransferRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        movements.transfer(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            new AccountId(body.sourceAccountId()),
            new AccountId(body.destinationAccountId()),
            money(body.amount(), body.currency()),
            body.description());
    return created(result, caller);
  }

  static ResponseEntity<TransactionResponse> created(
      IdempotentResult<TransactionDetails> result, Caller caller) {
    return Idempotency.created(
        result,
        details -> URI.create("/v1/transactions/" + details.transaction().id()),
        details -> TransactionResponse.from(details, caller.operator()));
  }

  private static Money money(long amount, String currency) {
    return new Money(amount, CurrencyCode.parse(currency));
  }
}
