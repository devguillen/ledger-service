package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.adapters.in.web.dto.AuthorizeHoldRequest;
import dev.guillen.ledger.adapters.in.web.dto.CaptureHoldRequest;
import dev.guillen.ledger.adapters.in.web.dto.HoldResponse;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Duration;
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
@RequestMapping(value = "/v1/holds", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(
    name = "Holds",
    description = "Two-phase reservations: authorize, then capture, void or expire")
class HoldController {

  private static final Duration DEFAULT_TTL = Hold.MAX_TTL;

  private final HoldService holds;
  private final Idempotency idempotency;

  HoldController(HoldService holds, Idempotency idempotency) {
    this.holds = holds;
    this.idempotency = idempotency;
  }

  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ResponseEntity<HoldResponse> authorizeHold(
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody AuthorizeHoldRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        holds.authorize(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            new AccountId(body.accountId()),
            new AccountId(body.destinationAccountId()),
            new Money(body.amount(), CurrencyCode.parse(body.currency())),
            body.expiresInSeconds() == null
                ? DEFAULT_TTL
                : Duration.ofSeconds(body.expiresInSeconds()));
    return Idempotency.created(
        result, hold -> URI.create("/v1/holds/" + hold.id()), HoldResponse::from);
  }

  @GetMapping("/{id}")
  HoldResponse getHold(@PathVariable UUID id) {
    return HoldResponse.from(holds.get(new HoldId(id)));
  }

  @PostMapping(value = "/{id}/capture", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<HoldResponse> captureHold(
      @PathVariable UUID id,
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody CaptureHoldRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        holds.capture(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            new HoldId(id),
            body.amount());
    return Idempotency.ok(result, HoldResponse::from);
  }

  @PostMapping("/{id}/void")
  ResponseEntity<HoldResponse> voidHold(
      @PathVariable UUID id,
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        holds.voidHold(
            caller, idempotency.request(caller, idempotencyKey, http, null), new HoldId(id));
    return Idempotency.ok(result, HoldResponse::from);
  }
}
