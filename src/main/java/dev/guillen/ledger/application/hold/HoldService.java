package dev.guillen.ledger.application.hold;

import dev.guillen.ledger.application.AccessPolicy;
import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.idempotency.IdempotencyRequest;
import dev.guillen.ledger.application.idempotency.IdempotencyService;
import dev.guillen.ledger.application.idempotency.IdempotentResult;
import dev.guillen.ledger.application.idempotency.ResourceType;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.DomainEventOutbox;
import dev.guillen.ledger.application.port.HoldRepository;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.application.posting.PostingService;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.event.HoldEvents;
import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Two-phase holds. Operator-only (enforced at the API edge). Lock order is always hold first, then
 * accounts, which keeps capture, void and the expiry sweeper deadlock-free with each other and with
 * transfers (which lock accounts only).
 */
public final class HoldService {

  private final AccountRepository accounts;
  private final HoldRepository holds;
  private final PostingService posting;
  private final IdempotencyService idempotency;
  private final TransactionRunner runner;
  private final IdGenerator ids;
  private final DomainEventOutbox outbox;
  private final LedgerMetrics metrics;
  private final Clock clock;

  public HoldService(
      AccountRepository accounts,
      HoldRepository holds,
      PostingService posting,
      IdempotencyService idempotency,
      TransactionRunner runner,
      IdGenerator ids,
      DomainEventOutbox outbox,
      LedgerMetrics metrics,
      Clock clock) {
    this.accounts = accounts;
    this.holds = holds;
    this.posting = posting;
    this.idempotency = idempotency;
    this.runner = runner;
    this.ids = ids;
    this.outbox = outbox;
    this.metrics = metrics;
    this.clock = clock;
  }

  public IdempotentResult<Hold> authorize(
      Caller caller,
      IdempotencyRequest request,
      AccountId source,
      AccountId destination,
      Money money,
      Duration ttl) {
    IdempotentResult<Hold> result =
        idempotent(
            request,
            () -> {
              // Only the source's funds change. The destination is read, not locked: its type and
              // currency never change, so a busy merchant account never delays authorizations.
              Account from = require(accounts.lockAll(List.of(source)), source);
              Account to =
                  accounts
                      .findById(destination)
                      .orElseThrow(() -> AccessPolicy.accountNotFound(destination.toString()));
              Hold hold =
                  Hold.authorize(
                      new HoldId(ids.next()),
                      caller.actor(),
                      from,
                      to,
                      money,
                      ttl,
                      clock.instant());
              accounts.saveBalances(List.of(from));
              holds.insert(hold);
              outbox.append(HoldEvents.authorized(hold));
              return hold;
            });
    recordIfFresh(result, "authorized");
    return result;
  }

  public IdempotentResult<Hold> capture(
      Caller caller, IdempotencyRequest request, HoldId id, long amount) {
    IdempotentResult<Hold> result =
        idempotent(
            request,
            () -> {
              Hold hold = holds.lockById(id).orElseThrow(() -> notFound(id));
              Map<AccountId, Account> locked =
                  accounts.lockAll(List.of(hold.accountId(), hold.destinationAccountId()));
              LedgerTransaction capture =
                  hold.capture(
                      caller.actor(),
                      amount,
                      new TransactionId(ids.next()),
                      require(locked, hold.accountId()),
                      require(locked, hold.destinationAccountId()),
                      clock.instant());
              posting.post(capture, locked);
              holds.update(hold);
              outbox.append(HoldEvents.captured(hold));
              return hold;
            });
    if (!result.replayed()) {
      metrics.transactionPosted(TransactionType.HOLD_CAPTURE);
    }
    recordIfFresh(result, "captured");
    return result;
  }

  public IdempotentResult<Hold> voidHold(Caller caller, IdempotencyRequest request, HoldId id) {
    IdempotentResult<Hold> result =
        idempotent(
            request,
            () -> {
              Hold hold = holds.lockById(id).orElseThrow(() -> notFound(id));
              Account source =
                  require(accounts.lockAll(List.of(hold.accountId())), hold.accountId());
              hold.voidHold(caller.actor(), source, clock.instant());
              accounts.saveBalances(List.of(source));
              holds.update(hold);
              outbox.append(HoldEvents.voided(hold));
              return hold;
            });
    recordIfFresh(result, "voided");
    return result;
  }

  public Hold get(HoldId id) {
    return holds.findById(id).orElseThrow(() -> notFound(id));
  }

  /**
   * Expires up to {@code batchSize} due holds in one transaction. Holds another transaction is
   * working on are skipped and picked up by a later run.
   *
   * @return how many holds expired
   */
  public int expireDue(int batchSize) {
    int expired =
        runner.inTransaction(
            () -> {
              Instant now = clock.instant();
              List<Hold> due = holds.lockDueForExpiry(now, batchSize);
              if (due.isEmpty()) {
                return 0;
              }
              Map<AccountId, Account> locked =
                  accounts.lockAll(due.stream().map(Hold::accountId).toList());
              for (Hold hold : due) {
                hold.expire(require(locked, hold.accountId()), now);
                holds.update(hold);
                outbox.append(HoldEvents.expired(hold));
              }
              accounts.saveBalances(locked.values());
              return due.size();
            });
    if (expired > 0) {
      metrics.holdEvent("expired", expired);
    }
    return expired;
  }

  private IdempotentResult<Hold> idempotent(IdempotencyRequest request, Supplier<Hold> action) {
    return runner.inTransaction(
        () ->
            idempotency.execute(
                request,
                ResourceType.HOLD,
                action,
                hold -> hold.id().value(),
                id -> holds.findById(new HoldId(id)).orElseThrow()));
  }

  private void recordIfFresh(IdempotentResult<Hold> result, String event) {
    if (!result.replayed()) {
      metrics.holdEvent(event, 1);
    }
  }

  private static Account require(Map<AccountId, Account> locked, AccountId id) {
    Account account = locked.get(id);
    if (account == null) {
      throw AccessPolicy.accountNotFound(id.toString());
    }
    return account;
  }

  private static LedgerException notFound(HoldId id) {
    return new LedgerException(ErrorCode.HOLD_NOT_FOUND, "Hold " + id + " not found");
  }
}
