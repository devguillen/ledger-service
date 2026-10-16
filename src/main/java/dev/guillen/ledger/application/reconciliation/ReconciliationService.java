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
import java.util.function.Supplier;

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
  private final Duration silence;

  /**
   * @param every how often the ledger is reconciled, by whichever replica gets the run
   * @param silence how long a run may go without a sign of life before it is presumed dead and
   *     another replica takes over; longer than any single check can take
   */
  public ReconciliationService(
      ReconciliationQueries queries,
      LedgerMetrics metrics,
      JobRuns runs,
      Clock clock,
      Duration every,
      Duration silence) {
    if (!every.isPositive() || !silence.isPositive()) {
      throw new IllegalArgumentException(
          "The reconciliation interval and silence must be positive: " + every + ", " + silence);
    }
    this.queries = queries;
    this.metrics = metrics;
    this.runs = runs;
    this.clock = clock;
    this.every = every;
    this.silence = silence;
  }

  /**
   * Reports what the last completed run found, whichever replica ran it, so the ledger's state is
   * the same on every replica and a repaired ledger clears the alarm everywhere. Every replica
   * calls it as soon as it starts and then regularly; nothing is reported before a run completes.
   */
  public void reportLastOutcome() {
    runs.lastOutcome(JOB)
        .ifPresent(last -> metrics.reconciliationCompleted(last.findings(), last.completedAt()));
  }

  /**
   * Reconciles if no other replica did so within the interval: the checks scan the whole ledger, so
   * replicas take turns instead of all scanning the primary. Empty when another replica has (or is
   * running) the current run. A run counts as completed once its outcome is stored, and only then
   * is it reported: the other replicas report the stored outcome, and this one must agree.
   */
  public Optional<ReconciliationReport> reconcileIfDue() {
    Optional<Instant> started = runs.tryStart(JOB, clock.instant(), every, silence);
    if (started.isEmpty()) {
      return Optional.empty();
    }
    Instant startedAt = started.get();
    try {
      ReconciliationReport report = check(() -> runs.heartbeat(JOB, startedAt, clock.instant()));
      int found = report.mismatches().size();
      if (runs.complete(JOB, startedAt, new JobRuns.Outcome(report.checkedAt(), found))) {
        metrics.reconciliationCompleted(found, report.checkedAt());
      }
      return Optional.of(report);
    } catch (RuntimeException | Error failure) {
      // A failed run is over too: the next one may start after the interval, not only once this
      // one is presumed dead. Its failure shows as a completion time that stops advancing.
      try {
        runs.finish(JOB, startedAt, clock.instant());
      } catch (RuntimeException alsoFailed) {
        failure.addSuppressed(alsoFailed);
      }
      throw failure;
    }
  }

  /** Checks the ledger now, on this replica, whatever the other replicas do, and reports it. */
  public ReconciliationReport reconcile() {
    ReconciliationReport report = check(() -> {});
    metrics.reconciliationCompleted(report.mismatches().size(), report.checkedAt());
    return report;
  }

  private ReconciliationReport check(Runnable signOfLife) {
    List<Supplier<List<Mismatch>>> checks =
        List.of(
            queries::balanceVersusPostings,
            queries::currencyTotals,
            queries::negativeCustomerFunds,
            queries::heldVersusActiveHolds);
    List<Mismatch> mismatches = new ArrayList<>();
    for (Supplier<List<Mismatch>> check : checks) {
      mismatches.addAll(check.get());
      signOfLife.run();
    }
    return new ReconciliationReport(clock.instant(), mismatches);
  }
}
