package dev.guillen.ledger.application.reconciliation;

import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Independently re-derives the ledger's invariants from stored data and reports every breach. The
 * caller decides how to surface the report (the scheduled job logs each mismatch at ERROR).
 */
public final class ReconciliationService {

  private final ReconciliationQueries queries;
  private final LedgerMetrics metrics;
  private final Clock clock;

  public ReconciliationService(ReconciliationQueries queries, LedgerMetrics metrics, Clock clock) {
    this.queries = queries;
    this.metrics = metrics;
    this.clock = clock;
  }

  public ReconciliationReport reconcile() {
    List<Mismatch> mismatches = new ArrayList<>();
    mismatches.addAll(queries.balanceVersusPostings());
    mismatches.addAll(queries.currencyTotals());
    mismatches.addAll(queries.negativeCustomerFunds());
    mismatches.addAll(queries.heldVersusActiveHolds());
    Instant completedAt = clock.instant();
    metrics.reconciliationCompleted(mismatches.size(), completedAt);
    return new ReconciliationReport(completedAt, mismatches);
  }
}
