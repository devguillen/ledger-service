package dev.guillen.ledger.application.port;

import dev.guillen.ledger.domain.transaction.TransactionType;

/** Business metrics. Call only after the corresponding change has committed. */
public interface LedgerMetrics {

  void transactionPosted(TransactionType type);

  /** {@code event} is one of authorized, captured, voided, expired. */
  void holdEvent(String event, int count);

  /** Mismatches found by the latest reconciliation run (0 when the ledger is consistent). */
  void reconciliationMismatches(int count);
}
