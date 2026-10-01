package dev.guillen.ledger.domain.hold;

import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * A two-phase reservation of funds: authorized now, then captured (fully or partially), voided, or
 * expired. While {@link HoldStatus#ACTIVE} its amount counts towards the source account's held
 * amount. It remembers who authorized it and who closed it (the system, for an expiry).
 */
public final class Hold {

  public static final Duration MIN_TTL = Duration.ofSeconds(60);
  public static final Duration MAX_TTL = Duration.ofDays(7);

  private final HoldId id;
  private final AccountId accountId;
  private final AccountId destinationAccountId;
  private final CurrencyCode currency;
  private final long amount;
  private final Instant expiresAt;
  private final Actor authorizedBy;
  private final Instant createdAt;
  private HoldStatus status;
  private Long capturedAmount;
  private TransactionId captureTransactionId;
  private Actor closedBy;
  private Instant updatedAt;

  private Hold(
      HoldId id,
      AccountId accountId,
      AccountId destinationAccountId,
      CurrencyCode currency,
      long amount,
      HoldStatus status,
      Instant expiresAt,
      Long capturedAmount,
      TransactionId captureTransactionId,
      Actor authorizedBy,
      Actor closedBy,
      Instant createdAt,
      Instant updatedAt) {
    this.id = Objects.requireNonNull(id, "id");
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.destinationAccountId =
        Objects.requireNonNull(destinationAccountId, "destinationAccountId");
    this.currency = Objects.requireNonNull(currency, "currency");
    this.amount = amount;
    this.status = Objects.requireNonNull(status, "status");
    this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
    this.capturedAmount = capturedAmount;
    this.captureTransactionId = captureTransactionId;
    this.authorizedBy = Objects.requireNonNull(authorizedBy, "authorizedBy");
    this.closedBy = closedBy;
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    if ((status == HoldStatus.ACTIVE) != (closedBy == null)) {
      throw new IllegalArgumentException(
          "Hold " + id + " is " + status + " but closedBy is " + closedBy);
    }
  }

  public static Hold authorize(
      HoldId id,
      Actor authorizedBy,
      Account source,
      Account destination,
      Money money,
      Duration ttl,
      Instant now) {
    Objects.requireNonNull(authorizedBy, "authorizedBy");
    if (ttl.compareTo(MIN_TTL) < 0 || ttl.compareTo(MAX_TTL) > 0) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED, "Hold time-to-live must be between 60 seconds and 7 days");
    }
    if (source.id().equals(destination.id())) {
      throw new LedgerException(ErrorCode.SAME_ACCOUNT, "A hold cannot pay into its own account");
    }
    for (Account account : new Account[] {source, destination}) {
      if (!account.isCustomer()) {
        throw new LedgerException(
            ErrorCode.INVALID_ACCOUNT_TYPE,
            "Account " + account.id() + " is not a customer account");
      }
      if (account.currency() != money.currency()) {
        throw LedgerTransaction.currencyMismatch(money.currency());
      }
    }
    source.placeHold(money.amount());
    return new Hold(
        id,
        source.id(),
        destination.id(),
        money.currency(),
        money.amount(),
        HoldStatus.ACTIVE,
        now.plus(ttl),
        null,
        null,
        authorizedBy,
        null,
        now,
        now);
  }

  public static Hold restore(
      HoldId id,
      AccountId accountId,
      AccountId destinationAccountId,
      CurrencyCode currency,
      long amount,
      HoldStatus status,
      Instant expiresAt,
      Long capturedAmount,
      TransactionId captureTransactionId,
      Actor authorizedBy,
      Actor closedBy,
      Instant createdAt,
      Instant updatedAt) {
    return new Hold(
        id,
        accountId,
        destinationAccountId,
        currency,
        amount,
        status,
        expiresAt,
        capturedAmount,
        captureTransactionId,
        authorizedBy,
        closedBy,
        createdAt,
        updatedAt);
  }

  /**
   * Releases the whole reservation and returns the transaction that moves {@code captureAmount} to
   * the destination. The caller must post that transaction in the same unit of work.
   */
  public LedgerTransaction capture(
      Actor capturedBy,
      long captureAmount,
      TransactionId transactionId,
      Account source,
      Account destination,
      Instant now) {
    requireSource(source);
    if (!destination.id().equals(destinationAccountId)) {
      throw new IllegalArgumentException(
          "Hold " + id + " pays into " + destinationAccountId + ", not " + destination.id());
    }
    requireOpen(now);
    if (captureAmount < 1) {
      throw new LedgerException(ErrorCode.VALIDATION_FAILED, "Capture amount must be positive");
    }
    if (captureAmount > amount) {
      throw new LedgerException(
          ErrorCode.CAPTURE_EXCEEDS_HOLD,
          "Cannot capture " + captureAmount + " from a hold of " + amount);
    }
    LedgerTransaction transaction =
        LedgerTransaction.holdCapture(
            transactionId,
            capturedBy,
            source,
            destination,
            new Money(captureAmount, currency),
            id,
            now);
    source.releaseHold(amount);
    close(HoldStatus.CAPTURED, capturedBy, now);
    capturedAmount = captureAmount;
    captureTransactionId = transactionId;
    return transaction;
  }

  public void voidHold(Actor voidedBy, Account source, Instant now) {
    Objects.requireNonNull(voidedBy, "voidedBy");
    requireSource(source);
    requireOpen(now);
    source.releaseHold(amount);
    close(HoldStatus.VOIDED, voidedBy, now);
  }

  /** Expiry is the service's own decision, so it is recorded as {@link Actor#SYSTEM}. */
  public void expire(Account source, Instant now) {
    requireSource(source);
    if (status != HoldStatus.ACTIVE || !isExpiredAt(now)) {
      throw new IllegalStateException("Hold " + id + " is not due for expiry at " + now);
    }
    source.releaseHold(amount);
    close(HoldStatus.EXPIRED, Actor.SYSTEM, now);
  }

  public boolean isExpiredAt(Instant now) {
    return !now.isBefore(expiresAt);
  }

  private void close(HoldStatus finalStatus, Actor by, Instant now) {
    status = finalStatus;
    closedBy = by;
    updatedAt = now;
  }

  private void requireSource(Account source) {
    if (!source.id().equals(accountId)) {
      throw new IllegalArgumentException(
          "Hold " + id + " is on account " + accountId + ", not " + source.id());
    }
  }

  /**
   * A hold past its deadline answers {@code HOLD_EXPIRED} whether or not the sweeper has marked it
   * yet, so clients see the same result regardless of sweeper timing.
   */
  private void requireOpen(Instant now) {
    if (status == HoldStatus.EXPIRED || (status == HoldStatus.ACTIVE && isExpiredAt(now))) {
      throw new LedgerException(ErrorCode.HOLD_EXPIRED, "Hold " + id + " expired at " + expiresAt);
    }
    if (status != HoldStatus.ACTIVE) {
      throw new LedgerException(ErrorCode.HOLD_NOT_ACTIVE, "Hold " + id + " is " + status);
    }
  }

  public HoldId id() {
    return id;
  }

  public AccountId accountId() {
    return accountId;
  }

  public AccountId destinationAccountId() {
    return destinationAccountId;
  }

  public CurrencyCode currency() {
    return currency;
  }

  public long amount() {
    return amount;
  }

  public HoldStatus status() {
    return status;
  }

  public Instant expiresAt() {
    return expiresAt;
  }

  public Long capturedAmount() {
    return capturedAmount;
  }

  public TransactionId captureTransactionId() {
    return captureTransactionId;
  }

  public Actor authorizedBy() {
    return authorizedBy;
  }

  /** Who captured, voided or (as {@link Actor#SYSTEM}) expired the hold; null while active. */
  public Actor closedBy() {
    return closedBy;
  }

  public Instant createdAt() {
    return createdAt;
  }

  public Instant updatedAt() {
    return updatedAt;
  }
}
