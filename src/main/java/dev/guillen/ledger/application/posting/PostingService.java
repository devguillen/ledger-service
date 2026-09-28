package dev.guillen.ledger.application.posting;

import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.DomainEventOutbox;
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.event.TransactionPosted;
import dev.guillen.ledger.domain.transaction.Entry;
import dev.guillen.ledger.domain.transaction.Ledger;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import java.util.List;
import java.util.Map;

/**
 * The single write path into the journal: apply to locked accounts, persist balances and postings,
 * and record the event, all in the caller's transaction.
 */
public final class PostingService {

  private final AccountRepository accounts;
  private final TransactionRepository transactions;
  private final DomainEventOutbox outbox;

  public PostingService(
      AccountRepository accounts, TransactionRepository transactions, DomainEventOutbox outbox) {
    this.accounts = accounts;
    this.transactions = transactions;
    this.outbox = outbox;
  }

  /** {@code locked} must contain every account of {@code tx}, locked in this transaction. */
  public LedgerTransaction post(LedgerTransaction tx, Map<AccountId, Account> locked) {
    List<Entry> entries = Ledger.post(tx, locked);
    accounts.saveBalances(tx.accountIds().stream().map(locked::get).toList());
    transactions.insert(tx, entries);
    outbox.append(TransactionPosted.of(tx));
    return tx;
  }
}
