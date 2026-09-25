package dev.guillen.ledger.domain;

import dev.guillen.ledger.domain.account.AccountId;
import java.util.UUID;

/**
 * Currencies the ledger accepts. Each one has a system settlement account that represents money
 * held outside the platform; its id is fixed so migrations can seed it.
 */
public enum CurrencyCode {
  BRL("00000000-0000-7000-8000-000000000986"),
  USD("00000000-0000-7000-8000-000000000840"),
  EUR("00000000-0000-7000-8000-000000000978");

  private final AccountId settlementAccountId;

  CurrencyCode(String settlementAccountId) {
    this.settlementAccountId = new AccountId(UUID.fromString(settlementAccountId));
  }

  public AccountId settlementAccountId() {
    return settlementAccountId;
  }

  /** Parses an exact, upper-case ISO 4217 code. */
  public static CurrencyCode parse(String code) {
    if (code != null) {
      for (CurrencyCode candidate : values()) {
        if (candidate.name().equals(code)) {
          return candidate;
        }
      }
    }
    throw new LedgerException(
        ErrorCode.UNSUPPORTED_CURRENCY, "Unsupported currency '" + code + "'");
  }
}
