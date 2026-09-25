package dev.guillen.ledger.domain;

import java.util.Objects;

/**
 * A strictly positive amount of a currency, in minor units (cents). Used for requested operation
 * amounts; signed ledger postings are plain {@code long}s.
 */
public record Money(long amount, CurrencyCode currency) {

  public static final long MAX_AMOUNT = 1_000_000_000_000L;

  public Money {
    Objects.requireNonNull(currency, "currency");
    if (amount < 1 || amount > MAX_AMOUNT) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED,
          "Amount must be between 1 and " + MAX_AMOUNT + " minor units, got " + amount);
    }
  }
}
