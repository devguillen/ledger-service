package dev.guillen.ledger.application.reconciliation;

import dev.guillen.ledger.application.port.JobRuns;
import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Independently re-derives the ledger's invariants from stored data and reports every breach. The
 * caller decides how to surface the report (the scheduled job logs each mismatch at ERROR).
 */
public final class ReconciliationService {

  static final String JOB = "reconciliation";

  private final ReconciliationQueries queries;
  private final LedgerMetrics metrics;
  private final JobRuns runs;
  private final Clock clock;
  private final Duration every;
  private final Duration abandonAfter;

  public ReconciliationService(
      ReconciliationQueries queries,
      LedgerMetrics metrics,
      JobRuns runs,
      Clock clock,
      Duration every,
      Duration abandonAfter) {
    this.queries = queries;
    this.metrics = metrics;
    this.runs = runs;
    this.clock = clock;
    this.every = every;
    this.abandonAfter = abandonAfter;
  }

  /**
   * Reconciles if no other replica did so within the interval: the checks scan the whole ledger, so
   * replicas take turns instead of all scanning the primary. Empty when another replica has (or is
   * running) the current run.
   */
  public Optional<ReconciliationReport> reconcileIfDue() {
    Optional<Instant> started = runs.tryStart(JOB, clock.instant(), every, abandonAfter);
    if (started.isEmpty()) {
      return Optional.empty();
    }
    try {
      return Optional.of(reconcile());
    } finally {
      // A failed run is over too: the next one may start after the interval, not only once this
      // one is presumed dead. Its failure shows as a completion time that stops advancing.
      runs.finish(JOB, started.get(), clock.instant());
    }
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
