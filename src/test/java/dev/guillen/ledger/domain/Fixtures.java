package dev.guillen.ledger.domain;

import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.account.AccountType;
import dev.guillen.ledger.domain.transaction.TransactionId;
import java.time.Instant;
import java.util.UUID;

public final class Fixtures {

  public static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
  public static final Actor ACTOR = new Actor("tester");

  private Fixtures() {}

  public static Account customer(CurrencyCode currency, long balance) {
    return customer("alice", currency, balance, 0);
  }

  public static Account customer(String owner, CurrencyCode currency, long balance, long held) {
    return Account.restore(
        new AccountId(UUID.randomUUID()),
        owner,
        AccountType.CUSTOMER,
        currency,
        balance,
        held,
        NOW);
  }

  public static Account settlement(CurrencyCode currency) {
    return Account.restore(
        currency.settlementAccountId(), "system", AccountType.SYSTEM, currency, 0, 0, NOW);
  }

  public static TransactionId txId() {
    return new TransactionId(UUID.randomUUID());
  }

  public static Money brl(long amount) {
    return new Money(amount, CurrencyCode.BRL);
  }
}
