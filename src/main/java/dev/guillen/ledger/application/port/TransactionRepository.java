package dev.guillen.ledger.application.port;

import dev.guillen.ledger.application.account.StatementEntry;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.Entry;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;
import java.util.List;
import java.util.Optional;

public interface TransactionRepository {

  /**
   * Appends a posted transaction and its entries.
   *
   * @throws dev.guillen.ledger.domain.LedgerException with {@code TRANSACTION_ALREADY_REVERSED} if
   *     it reverses a transaction that already has a reversal
   */
  void insert(LedgerTransaction transaction, List<Entry> entries);

  Optional<LedgerTransaction> findById(TransactionId id);

  Optional<TransactionId> findReversalOf(TransactionId id);

  /** Entries of an account, newest first, strictly older than {@code beforeSeq} when given. */
  List<StatementEntry> findStatement(AccountId accountId, Long beforeSeq, int limit);
}
