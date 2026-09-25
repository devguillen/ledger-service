package dev.guillen.ledger.domain.transaction;

import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Applies transactions to accounts atomically: either every posting applies or none does. */
public final class Ledger {

  private Ledger() {}

  /**
   * Validates every posting against its (locked) account, then applies them all.
   *
   * @return the applied entries, in posting order, with each account's resulting balance
   */
  public static List<Entry> post(LedgerTransaction tx, Map<AccountId, Account> accounts) {
    List<Account> targets = new ArrayList<>(tx.postings().size());
    for (Posting posting : tx.postings()) {
      Account account = accounts.get(posting.accountId());
      if (account == null) {
        throw new IllegalStateException(
            "Account " + posting.accountId() + " was not loaded for transaction " + tx.id());
      }
      if (account.currency() != tx.currency()) {
        throw new LedgerException(
            ErrorCode.CURRENCY_MISMATCH,
            "Account " + account.id() + " is in " + account.currency() + ", not " + tx.currency());
      }
      account.checkCanApply(posting.amount());
      targets.add(account);
    }

    List<Entry> entries = new ArrayList<>(targets.size());
    for (int i = 0; i < targets.size(); i++) {
      Posting posting = tx.postings().get(i);
      long balanceAfter = targets.get(i).applyPosting(posting.amount());
      entries.add(new Entry(posting.accountId(), posting.amount(), balanceAfter));
    }
    return List.copyOf(entries);
  }
}
