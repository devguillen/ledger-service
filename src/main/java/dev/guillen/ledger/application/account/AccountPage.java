package dev.guillen.ledger.application.account;

import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import java.util.List;

/** One page of a listing, oldest first; {@code nextAfter} is null on the last page. */
public record AccountPage(List<Account> items, AccountId nextAfter) {}
