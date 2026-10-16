package dev.guillen.ledger.adapters.in.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

class LedgerJobsTest {

  /** A batch of 0 would expire nothing, forever, in a tight loop of empty transactions. */
  @Test
  void aHoldExpiryBatchSizeBelowOneIsRefusedAtStartup() {
    assertThatThrownBy(() -> new LedgerJobs(null, null, null, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("hold-expiry-batch-size");
  }

  /**
   * A replica that just started reports the ledger's state at once (no initial delay), so a deploy
   * does not leave the mismatch gauge unknown, and then every minute.
   */
  @Test
  void theLastReconciliationIsReportedAsSoonAsAReplicaStartsThenEveryMinute() throws Exception {
    Scheduled schedule =
        LedgerJobs.class.getDeclaredMethod("reportReconciliation").getAnnotation(Scheduled.class);

    assertThat(schedule.initialDelay()).isEqualTo(-1);
    assertThat(schedule.initialDelayString()).isEmpty();
    assertThat(schedule.fixedDelayString())
        .isEqualTo("${ledger.jobs.reconciliation-report-interval:1m}");
  }
}
