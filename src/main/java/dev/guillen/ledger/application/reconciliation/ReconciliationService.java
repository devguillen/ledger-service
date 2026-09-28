package dev.guillen.ledger.application.reconciliation;

import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Independently re-derives the ledger's invariants from stored data and reports every breach. */
public final class ReconciliationService {

  private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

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
    for (Mismatch mismatch : mismatches) {
      log.error(
          "Ledger invariant violated: {} for {} ({})",
          mismatch.invariant(),
          mismatch.subject(),
          mismatch.detail());
    }
    metrics.reconciliationMismatches(mismatches.size());
    return new ReconciliationReport(clock.instant(), mismatches);
  }
}
