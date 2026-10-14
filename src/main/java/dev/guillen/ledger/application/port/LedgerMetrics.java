package dev.guillen.ledger.application.port;

import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Instant;

/** Business metrics. Call only after the corresponding change has committed. */
public interface LedgerMetrics {

  void transactionPosted(TransactionType type);

  /** {@code event} is one of authorized, captured, voided, expired. */
  void holdEvent(String event, int count);

  /**
   * A reconciliation run checked every invariant and found {@code mismatches} violations (0 when
   * the ledger is consistent). A run that fails part-way reports nothing, so its absence shows.
   */
  void reconciliationCompleted(int mismatches, Instant completedAt);
}
