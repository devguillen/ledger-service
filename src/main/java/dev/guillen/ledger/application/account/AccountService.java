package dev.guillen.ledger.application.account;

import dev.guillen.ledger.application.AccessPolicy;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.idempotency.IdempotencyRequest;
import dev.guillen.ledger.application.idempotency.IdempotencyService;
import dev.guillen.ledger.application.idempotency.IdempotentResult;
import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.DomainEventOutbox;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.event.AccountOpened;
import java.time.Clock;
import java.util.List;

public final class AccountService {

  private final AccountRepository accounts;
  private final IdempotencyService idempotency;
  private final TransactionRunner runner;
  private final IdGenerator ids;
  private final DomainEventOutbox outbox;
  private final Clock clock;

  public AccountService(
      AccountRepository accounts,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      DomainEventOutbox outbox,
      Clock clock) {
    this.accounts = accounts;
    this.idempotency = idempotency;
    this.runner = runner;
    this.ids = ids;
    this.outbox = outbox;
    this.clock = clock;
  }

  public IdempotentResult<Account> open(
      Caller caller, IdempotencyRequest request, CurrencyCode currency) {
    return runner.inTransaction(
        () ->
            idempotency.execute(
                request,
                ResourceType.ACCOUNT,
                () -> {
                  Account account =
                      Account.openCustomer(
                          new AccountId(ids.next()), caller.subject(), currency, clock.instant());
                  accounts.insert(account);
                  outbox.append(AccountOpened.of(account));
                  return account.id().value();
                },
                id -> accounts.findById(new AccountId(id)).orElseThrow()));
  }

  public Account get(Caller caller, AccountId id) {
    Account account =
        accounts.findById(id).orElseThrow(() -> AccessPolicy.accountNotFound(id.toString()));
    AccessPolicy.requireAccountAccess(caller, account);
    return account;
  }

  public List<Account> listMine(Caller caller) {
    return accounts.findByOwner(caller.subject());
  }
}
