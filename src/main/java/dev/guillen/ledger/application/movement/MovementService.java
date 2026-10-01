package dev.guillen.ledger.application.movement;

import dev.guillen.ledger.application.AccessPolicy;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.idempotency.IdempotencyRequest;
import dev.guillen.ledger.application.idempotency.IdempotencyService;
import dev.guillen.ledger.application.idempotency.IdempotentResult;
import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.application.posting.PostingService;
import dev.guillen.ledger.application.transaction.TransactionDetails;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/** Money in (deposit), money out (withdrawal) and money between customers (transfer). */
public final class MovementService {

  private final AccountRepository accounts;
  private final TransactionRepository transactions;
  private final PostingService posting;
  private final IdempotencyService idempotency;
  private final TransactionRunner runner;
  private final IdGenerator ids;
  private final LedgerMetrics metrics;
  private final Clock clock;

  public MovementService(
      AccountRepository accounts,
      TransactionRepository transactions,
      PostingService posting,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      LedgerMetrics metrics,
      Clock clock) {
    this.accounts = accounts;
    this.transactions = transactions;
    this.posting = posting;
    this.idempotency = idempotency;
    this.runner = runner;
    this.ids = ids;
    this.metrics = metrics;
    this.clock = clock;
  }

  /** Operator-only (enforced at the API edge): external money arrives in a customer account. */
  public IdempotentResult<TransactionDetails> deposit(
      Caller caller,
      IdempotencyRequest request,
      AccountId target,
      Money money,
      String description) {
    AccountId settlement = money.currency().settlementAccountId();
    return record(
        request,
        TransactionType.DEPOSIT,
        List.of(settlement, target),
        locked ->
            LedgerTransaction.deposit(
                newTransactionId(),
                caller.actor(),
                require(locked, settlement),
                require(locked, target),
                money,
                description,
                clock.instant()));
  }

  public IdempotentResult<TransactionDetails> withdraw(
      Caller caller,
      IdempotencyRequest request,
      AccountId source,
      Money money,
      String description) {
    AccountId settlement = money.currency().settlementAccountId();
    return record(
        request,
        TransactionType.WITHDRAWAL,
        List.of(source, settlement),
        locked -> {
          Account from = require(locked, source);
          AccessPolicy.requireAccountAccess(caller, from);
          return LedgerTransaction.withdrawal(
              newTransactionId(),
              caller.actor(),
              from,
              require(locked, settlement),
              money,
              description,
              clock.instant());
        });
  }

  public IdempotentResult<TransactionDetails> transfer(
      Caller caller,
      IdempotencyRequest request,
      AccountId source,
      AccountId destination,
      Money money,
      String description) {
    return record(
        request,
        TransactionType.TRANSFER,
        List.of(source, destination),
        locked -> {
          Account from = require(locked, source);
          AccessPolicy.requireAccountAccess(caller, from);
          return LedgerTransaction.transfer(
              newTransactionId(),
              caller.actor(),
              from,
              require(locked, destination),
              money,
              description,
              clock.instant());
        });
  }

  private IdempotentResult<TransactionDetails> record(
      IdempotencyRequest request,
      TransactionType type,
      List<AccountId> accountIds,
      Function<Map<AccountId, Account>, LedgerTransaction> build) {
    IdempotentResult<TransactionDetails> result =
        runner.inTransaction(
            () ->
                idempotency.execute(
                    request,
                    ResourceType.TRANSACTION,
                    () -> {
                      Map<AccountId, Account> locked = accounts.lockAll(accountIds);
                      return new TransactionDetails(
                          posting.post(build.apply(locked), locked), null);
                    },
                    details -> details.transaction().id().value(),
                    this::details));
    if (!result.replayed()) {
      metrics.transactionPosted(type);
    }
    return result;
  }

  private TransactionDetails details(UUID id) {
    TransactionId transactionId = new TransactionId(id);
    return new TransactionDetails(
        transactions.findById(transactionId).orElseThrow(),
        transactions.findReversalOf(transactionId).orElse(null));
  }

  private TransactionId newTransactionId() {
    return new TransactionId(ids.next());
  }

  private static Account require(Map<AccountId, Account> locked, AccountId id) {
    Account account = locked.get(id);
    if (account == null) {
      throw AccessPolicy.accountNotFound(id.toString());
    }
    return account;
  }
}
