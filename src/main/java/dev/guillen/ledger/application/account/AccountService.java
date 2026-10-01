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
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.event.AccountOpened;
import java.time.Clock;
import java.util.List;

public final class AccountService {

  public static final int MAX_PAGE_SIZE = 100;

  private final AccountRepository accounts;
  private final TransactionRepository transactions;
  private final IdempotencyService idempotency;
  private final TransactionRunner runner;
  private final IdGenerator ids;
  private final DomainEventOutbox outbox;
  private final Clock clock;

  public AccountService(
      AccountRepository accounts,
      TransactionRepository transactions,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      DomainEventOutbox outbox,
      Clock clock) {
    this.accounts = accounts;
    this.transactions = transactions;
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
                  return account;
                },
                account -> account.id().value(),
                id -> accounts.findById(new AccountId(id)).orElseThrow()));
  }

  public Account get(Caller caller, AccountId id) {
    Account account =
        accounts.findById(id).orElseThrow(() -> AccessPolicy.accountNotFound(id.toString()));
    AccessPolicy.requireAccountAccess(caller, account);
    return account;
  }

  /**
   * The caller's own customer accounts, oldest first; pass the previous page's {@code nextAfter} to
   * continue. Operators list the accounts they own, like anyone else.
   */
  public AccountPage listMine(Caller caller, AccountId after, int limit) {
    requirePageSize(limit);
    List<Account> found = accounts.findByOwner(caller.subject(), after, limit + 1);
    if (found.size() <= limit) {
      return new AccountPage(found, null);
    }
    List<Account> page = List.copyOf(found.subList(0, limit));
    return new AccountPage(page, page.getLast().id());
  }

  /** Newest entries first; pass the previous page's {@code nextBeforeSeq} to continue. */
  public StatementPage statement(Caller caller, AccountId id, Long beforeSeq, int limit) {
    requirePageSize(limit);
    get(caller, id);
    List<StatementEntry> entries = transactions.findStatement(id, beforeSeq, limit + 1);
    if (entries.size() <= limit) {
      return new StatementPage(entries, null);
    }
    List<StatementEntry> page = entries.subList(0, limit);
    return new StatementPage(List.copyOf(page), page.getLast().seq());
  }

  private static void requirePageSize(int limit) {
    if (limit < 1 || limit > MAX_PAGE_SIZE) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED, "Page size must be between 1 and " + MAX_PAGE_SIZE);
    }
  }
}
