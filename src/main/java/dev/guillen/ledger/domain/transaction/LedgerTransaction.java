package dev.guillen.ledger.domain.transaction;

import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.account.AccountType;
import dev.guillen.ledger.domain.hold.HoldId;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * An immutable, balanced set of postings. Every transaction sums to exactly zero, so money is only
 * ever moved, never created or destroyed. {@code initiatedBy} records who caused it (audit trail).
 */
public record LedgerTransaction(
    TransactionId id,
    TransactionType type,
    CurrencyCode currency,
    List<Posting> postings,
    String description,
    TransactionId reverses,
    Actor initiatedBy,
    Instant createdAt) {

  public static final int MAX_DESCRIPTION_LENGTH = 500;

  public LedgerTransaction {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(currency, "currency");
    Objects.requireNonNull(initiatedBy, "initiatedBy");
    Objects.requireNonNull(createdAt, "createdAt");
    postings = List.copyOf(postings);
    if (postings.size() < 2) {
      throw new IllegalArgumentException("A transaction needs at least two postings");
    }
    long sum = 0;
    Set<AccountId> seen = new HashSet<>();
    for (Posting posting : postings) {
      sum = Math.addExact(sum, posting.amount());
      if (!seen.add(posting.accountId())) {
        throw new IllegalArgumentException(
            "Account " + posting.accountId() + " appears twice in transaction " + id);
      }
    }
    if (sum != 0) {
      throw new IllegalArgumentException("Transaction " + id + " is unbalanced by " + sum);
    }
    // Characters are code points, as the database and the API contract count them.
    if (description != null
        && description.codePointCount(0, description.length()) > MAX_DESCRIPTION_LENGTH) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED,
          "Description must be at most " + MAX_DESCRIPTION_LENGTH + " characters");
    }
    if (description != null && !isWellFormedText(description)) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED,
          "Description must not contain control characters or unpaired surrogates");
    }
    if ((type == TransactionType.REVERSAL) != (reverses != null)) {
      throw new IllegalArgumentException("Only reversals reference another transaction");
    }
  }

  public static LedgerTransaction deposit(
      TransactionId id,
      Actor initiatedBy,
      Account settlement,
      Account target,
      Money money,
      String description,
      Instant now) {
    requireSettlement(settlement);
    requireCustomer(target);
    requireCurrency(money, settlement, target);
    return movement(
        id, TransactionType.DEPOSIT, initiatedBy, settlement, target, money, description, now);
  }

  public static LedgerTransaction withdrawal(
      TransactionId id,
      Actor initiatedBy,
      Account source,
      Account settlement,
      Money money,
      String description,
      Instant now) {
    requireSettlement(settlement);
    requireCustomer(source);
    requireCurrency(money, source, settlement);
    return movement(
        id, TransactionType.WITHDRAWAL, initiatedBy, source, settlement, money, description, now);
  }

  public static LedgerTransaction transfer(
      TransactionId id,
      Actor initiatedBy,
      Account source,
      Account destination,
      Money money,
      String description,
      Instant now) {
    if (source.id().equals(destination.id())) {
      throw new LedgerException(ErrorCode.SAME_ACCOUNT, "Cannot transfer to the same account");
    }
    requireCustomer(source);
    requireCustomer(destination);
    requireCurrency(money, source, destination);
    return movement(
        id, TransactionType.TRANSFER, initiatedBy, source, destination, money, description, now);
  }

  public static LedgerTransaction holdCapture(
      TransactionId id,
      Actor initiatedBy,
      Account source,
      Account destination,
      Money money,
      HoldId hold,
      Instant now) {
    requireCurrency(money, source, destination);
    return movement(
        id,
        TransactionType.HOLD_CAPTURE,
        initiatedBy,
        source,
        destination,
        money,
        "capture of hold " + hold,
        now);
  }

  /** Builds the compensating transaction that undoes this one. */
  public LedgerTransaction reverse(
      TransactionId reversalId, Actor reversedBy, String reason, Instant now) {
    if (type == TransactionType.REVERSAL) {
      throw new LedgerException(
          ErrorCode.REVERSAL_NOT_ALLOWED, "Transaction " + id + " is itself a reversal");
    }
    List<Posting> negated =
        postings.stream().map(p -> new Posting(p.accountId(), -p.amount())).toList();
    return new LedgerTransaction(
        reversalId, TransactionType.REVERSAL, currency, negated, reason, id, reversedBy, now);
  }

  /** No control characters and no unpaired UTF-16 surrogates (which cannot round-trip as UTF-8). */
  private static boolean isWellFormedText(String text) {
    return text.codePoints()
        .noneMatch(
            cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE);
  }

  public Set<AccountId> accountIds() {
    Set<AccountId> ids = new LinkedHashSet<>();
    postings.forEach(p -> ids.add(p.accountId()));
    return ids;
  }

  private static LedgerTransaction movement(
      TransactionId id,
      TransactionType type,
      Actor initiatedBy,
      Account from,
      Account to,
      Money money,
      String description,
      Instant now) {
    return new LedgerTransaction(
        id,
        type,
        money.currency(),
        List.of(new Posting(from.id(), -money.amount()), new Posting(to.id(), money.amount())),
        description,
        null,
        initiatedBy,
        now);
  }

  private static void requireCustomer(Account account) {
    if (!account.isCustomer()) {
      throw new LedgerException(
          ErrorCode.INVALID_ACCOUNT_TYPE, "Account " + account.id() + " is not a customer account");
    }
  }

  private static void requireSettlement(Account account) {
    if (account.type() != AccountType.SYSTEM
        || !account.id().equals(account.currency().settlementAccountId())) {
      throw new IllegalArgumentException(account.id() + " is not a settlement account");
    }
  }

  private static void requireCurrency(Money money, Account... accounts) {
    for (Account account : accounts) {
      if (account.currency() != money.currency()) {
        throw currencyMismatch(money.currency());
      }
    }
  }

  /**
   * Names only the requested currency: one of the accounts may belong to someone else, whose
   * details must not leak through an error message.
   */
  public static LedgerException currencyMismatch(CurrencyCode requested) {
    return new LedgerException(
        ErrorCode.CURRENCY_MISMATCH, "Not every account involved is held in " + requested);
  }
}
