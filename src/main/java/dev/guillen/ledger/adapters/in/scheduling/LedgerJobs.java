package dev.guillen.ledger.adapters.in.scheduling;

import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.application.housekeeping.HousekeepingService;
import dev.guillen.ledger.application.reconciliation.ReconciliationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Time-driven use cases. Each is safe to run on every instance at once: expiry claims holds with
 * SKIP LOCKED, reconciliation only reads (and replicas take turns at it), and purges are
 * idempotent. Spring logs and suppresses a failed run, so one bad run never stops the schedule.
 */
@Component
@ConditionalOnProperty(name = "ledger.jobs.enabled", havingValue = "true", matchIfMissing = true)
class LedgerJobs {

  private static final Logger log = LoggerFactory.getLogger(LedgerJobs.class);

  private final HoldService holds;
  private final ReconciliationService reconciliation;
  private final HousekeepingService housekeeping;
  private final int expiryBatchSize;

  LedgerJobs(
      HoldService holds,
      ReconciliationService reconciliation,
      HousekeepingService housekeeping,
      @Value("${ledger.jobs.hold-expiry-batch-size:500}") int expiryBatchSize) {
    if (expiryBatchSize < 1) {
      throw new IllegalArgumentException(
          "ledger.jobs.hold-expiry-batch-size must be at least 1: " + expiryBatchSize);
    }
    this.holds = holds;
    this.reconciliation = reconciliation;
    this.housekeeping = housekeeping;
    this.expiryBatchSize = expiryBatchSize;
  }

  @Scheduled(fixedDelayString = "${ledger.jobs.hold-expiry-interval:5s}")
  void expireHolds() {
    int total = 0;
    int expired;
    do {
      expired = holds.expireDue(expiryBatchSize);
      total += expired;
    } while (expired == expiryBatchSize);
    if (total > 0) {
      log.info("Expired {} holds", total);
    }
  }

  @Scheduled(
      fixedDelayString = "${ledger.jobs.reconciliation-interval:5m}",
      initialDelayString = "${ledger.jobs.reconciliation-initial-delay:30s}")
  void reconcile() {
    var due = reconciliation.reconcileIfDue();
    if (due.isEmpty()) {
      log.debug("Reconciliation skipped: another replica ran it within the interval");
      return;
    }
    var report = due.get();
    if (report.clean()) {
      log.info("Reconciliation clean");
      return;
    }
    for (var mismatch : report.mismatches()) {
      log.error(
          "Ledger invariant violated: {} for {} ({})",
          mismatch.invariant(),
          mismatch.subject(),
          mismatch.detail());
    }
  }

  /**
   * Every replica reports the last reconciliation, whichever replica ran it: at once when it starts
   * (no initial delay, so a deploy never leaves the gauges unknown) and then every minute.
   */
  @Scheduled(fixedDelayString = "${ledger.jobs.reconciliation-report-interval:1m}")
  void reportReconciliation() {
    reconciliation.reportLastOutcome();
  }

  @Scheduled(
      fixedDelayString = "${ledger.jobs.housekeeping-interval:1h}",
      initialDelayString = "${ledger.jobs.housekeeping-initial-delay:1m}")
  void purgeIdempotencyKeys() {
    log.info("Purged {} expired idempotency keys", housekeeping.purgeExpiredIdempotencyKeys());
  }
}
