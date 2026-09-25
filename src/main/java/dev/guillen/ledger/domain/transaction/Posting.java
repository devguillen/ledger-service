package dev.guillen.ledger.domain.transaction;

import dev.guillen.ledger.domain.account.AccountId;
import java.util.Objects;

/** One leg of a transaction: credit when positive, debit when negative. */
public record Posting(AccountId accountId, long amount) {

  public Posting {
    Objects.requireNonNull(accountId, "accountId");
    if (amount == 0) {
      throw new IllegalArgumentException("Posting amount must not be zero");
    }
  }
}
