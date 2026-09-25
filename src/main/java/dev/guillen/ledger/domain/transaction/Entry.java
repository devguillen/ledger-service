package dev.guillen.ledger.domain.transaction;

import dev.guillen.ledger.domain.account.AccountId;

/** A posting as it was applied: the account's balance right after it. */
public record Entry(AccountId accountId, long amount, long balanceAfter) {}
