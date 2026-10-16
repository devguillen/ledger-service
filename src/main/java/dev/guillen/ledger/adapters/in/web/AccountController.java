package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.adapters.in.web.dto.AccountPageResponse;
import dev.guillen.ledger.adapters.in.web.dto.AccountResponse;
import dev.guillen.ledger.adapters.in.web.dto.OpenAccountRequest;
import dev.guillen.ledger.adapters.in.web.dto.StatementEntryResponse;
import dev.guillen.ledger.adapters.in.web.dto.StatementResponse;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.account.AccountPage;
import dev.guillen.ledger.application.account.AccountService;
import dev.guillen.ledger.application.account.StatementPage;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
// JSON only, as the contract says, decided before the handler runs: a 406 or 415 means
// nothing happened.
@RequestMapping(value = "/v1/accounts", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Accounts", description = "Customer wallets and their statements")
class AccountController {

  private final AccountService accounts;
  private final Idempotency idempotency;

  AccountController(AccountService accounts, Idempotency idempotency) {
    this.accounts = accounts;
    this.idempotency = idempotency;
  }

  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  ResponseEntity<AccountResponse> openAccount(
      @RequestHeader(name = Idempotency.KEY_HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody OpenAccountRequest body,
      JwtAuthenticationToken authentication,
      HttpServletRequest http) {
    Caller caller = Callers.from(authentication);
    var result =
        accounts.open(
            caller,
            idempotency.request(caller, idempotencyKey, http, body),
            CurrencyCode.parse(body.currency()));
    return Idempotency.created(result, AccountController::location, AccountResponse::from);
  }

  @GetMapping
  AccountPageResponse listAccounts(
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(AccountService.MAX_PAGE_SIZE) int limit,
      JwtAuthenticationToken authentication) {
    AccountId after = cursor == null ? null : PageCursors.accountsAfter(cursor);
    AccountPage page = accounts.listMine(Callers.from(authentication), after, limit);
    return new AccountPageResponse(
        page.items().stream().map(AccountResponse::from).toList(),
        page.nextAfter() == null ? null : PageCursors.accounts(page.nextAfter()));
  }

  @GetMapping("/{id}")
  AccountResponse getAccount(@PathVariable UUID id, JwtAuthenticationToken authentication) {
    return AccountResponse.from(accounts.get(Callers.from(authentication), new AccountId(id)));
  }

  @GetMapping("/{id}/entries")
  StatementResponse getStatement(
      @PathVariable UUID id,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(AccountService.MAX_PAGE_SIZE) int limit,
      JwtAuthenticationToken authentication) {
    Long beforeSeq = cursor == null ? null : PageCursors.statementBeforeSeq(cursor);
    StatementPage page =
        accounts.statement(Callers.from(authentication), new AccountId(id), beforeSeq, limit);
    return new StatementResponse(
        page.items().stream().map(StatementEntryResponse::from).toList(),
        page.nextBeforeSeq() == null ? null : PageCursors.statement(page.nextBeforeSeq()));
  }

  private static URI location(Account account) {
    return URI.create("/v1/accounts/" + account.id());
  }
}
