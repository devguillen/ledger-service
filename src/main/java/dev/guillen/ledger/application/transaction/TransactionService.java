package dev.guillen.ledger.application.transaction;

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
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

public final class TransactionService {

  private final AccountRepository accounts;
  private final TransactionRepository transactions;
  private final PostingService posting;
  private final IdempotencyService idempotency;
  private final TransactionRunner runner;
  private final IdGenerator ids;
  private final LedgerMetrics metrics;
  private final Clock clock;

  public TransactionService(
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

  /** Customers see a transaction only if it touches one of their accounts. */
  public TransactionDetails get(Caller caller, TransactionId id) {
    LedgerTransaction tx = transactions.findById(id).orElseThrow(() -> notFound(id));
    if (!caller.operator()
        && accounts.findAllByIds(tx.accountIds()).stream()
            .noneMatch(account -> AccessPolicy.canAccess(caller, account))) {
      throw notFound(id);
    }
    return details(id.value());
  }

  /**
   * Operator-only (enforced at the API edge). Posts the compensating transaction; history is never
   * edited. Concurrent reversals of one transaction serialize on the account locks, and the second
   * sees the first.
   */
  public IdempotentResult<TransactionDetails> reverse(
      Caller caller, IdempotencyRequest request, TransactionId id, String reason) {
    IdempotentResult<TransactionDetails> result =
        runner.inTransaction(
            () ->
                idempotency.execute(
                    request,
                    ResourceType.TRANSACTION,
                    () -> {
                      LedgerTransaction original =
                          transactions.findById(id).orElseThrow(() -> notFound(id));
                      LedgerTransaction reversal =
                          original.reverse(
                              new TransactionId(ids.next()),
                              caller.actor(),
                              reason,
                              clock.instant());
                      Map<AccountId, Account> locked = accounts.lockAll(original.accountIds());
                      if (transactions.findReversalOf(id).isPresent()) {
                        throw new LedgerException(
                            ErrorCode.TRANSACTION_ALREADY_REVERSED,
                            "Transaction " + id + " has already been reversed");
                      }
                      return new TransactionDetails(posting.post(reversal, locked), null);
                    },
                    details -> details.transaction().id().value(),
                    this::details));
    if (!result.replayed()) {
      metrics.transactionPosted(TransactionType.REVERSAL);
    }
    return result;
  }

  private TransactionDetails details(UUID id) {
    TransactionId transactionId = new TransactionId(id);
    return new TransactionDetails(
        transactions.findById(transactionId).orElseThrow(() -> notFound(transactionId)),
        transactions.findReversalOf(transactionId).orElse(null));
  }

  private static LedgerException notFound(TransactionId id) {
    return new LedgerException(ErrorCode.TRANSACTION_NOT_FOUND, "Transaction " + id + " not found");
  }
}
