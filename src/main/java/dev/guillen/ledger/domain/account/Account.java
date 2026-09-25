package dev.guillen.ledger.domain.account;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import java.time.Instant;
import java.util.Objects;

/**
 * A ledger account. {@code balance} is the sum of all postings; {@code heldAmount} is reserved by
 * active holds, so customers can spend only {@code balance - heldAmount}.
 *
 * <p>Instances are mutable and meant to be used only while the account row is locked.
 */
public final class Account {

  private final AccountId id;
  private final String ownerId;
  private final AccountType type;
  private final CurrencyCode currency;
  private final Instant createdAt;
  private long balance;
  private long heldAmount;

  private Account(
      AccountId id,
      String ownerId,
      AccountType type,
      CurrencyCode currency,
      long balance,
      long heldAmount,
      Instant createdAt) {
    this.id = Objects.requireNonNull(id, "id");
    this.ownerId = Objects.requireNonNull(ownerId, "ownerId");
    this.type = Objects.requireNonNull(type, "type");
    this.currency = Objects.requireNonNull(currency, "currency");
    this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    this.balance = balance;
    this.heldAmount = heldAmount;
  }

  public static Account openCustomer(
      AccountId id, String ownerId, CurrencyCode currency, Instant now) {
    return new Account(id, ownerId, AccountType.CUSTOMER, currency, 0, 0, now);
  }

  public static Account restore(
      AccountId id,
      String ownerId,
      AccountType type,
      CurrencyCode currency,
      long balance,
      long heldAmount,
      Instant createdAt) {
    return new Account(id, ownerId, type, currency, balance, heldAmount, createdAt);
  }

  /**
   * Fails if applying {@code signedAmount} would break this account's rules, without changing it.
   */
  public void checkCanApply(long signedAmount) {
    long newBalance = Math.addExact(balance, signedAmount);
    if (isCustomer() && signedAmount < 0 && Math.subtractExact(newBalance, heldAmount) < 0) {
      throw new LedgerException(
          ErrorCode.INSUFFICIENT_FUNDS,
          "Account " + id + " has insufficient available funds for a debit of " + -signedAmount);
    }
  }

  /** Applies a signed posting (credit positive, debit negative) and returns the new balance. */
  public long applyPosting(long signedAmount) {
    checkCanApply(signedAmount);
    balance += signedAmount;
    return balance;
  }

  public void placeHold(long amount) {
    requirePositive(amount);
    if (availableBalance() < amount) {
      throw new LedgerException(
          ErrorCode.INSUFFICIENT_FUNDS,
          "Account " + id + " has insufficient available funds for a hold of " + amount);
    }
    heldAmount = Math.addExact(heldAmount, amount);
  }

  public void releaseHold(long amount) {
    requirePositive(amount);
    if (heldAmount < amount) {
      throw new IllegalStateException(
          "Account " + id + " holds " + heldAmount + ", cannot release " + amount);
    }
    heldAmount -= amount;
  }

  public long availableBalance() {
    return balance - heldAmount;
  }

  public boolean isCustomer() {
    return type == AccountType.CUSTOMER;
  }

  public boolean isOwnedBy(String subject) {
    return ownerId.equals(subject);
  }

  public AccountId id() {
    return id;
  }

  public String ownerId() {
    return ownerId;
  }

  public AccountType type() {
    return type;
  }

  public CurrencyCode currency() {
    return currency;
  }

  public long balance() {
    return balance;
  }

  public long heldAmount() {
    return heldAmount;
  }

  public Instant createdAt() {
    return createdAt;
  }

  private static void requirePositive(long amount) {
    if (amount <= 0) {
      throw new IllegalArgumentException("Hold amount must be positive, got " + amount);
    }
  }
}
