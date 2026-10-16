package dev.guillen.ledger.adapters.in.scheduling;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LedgerJobsTest {

  /** A batch of 0 would expire nothing, forever, in a tight loop of empty transactions. */
  @Test
  void aHoldExpiryBatchSizeBelowOneIsRefusedAtStartup() {
    assertThatThrownBy(() -> new LedgerJobs(null, null, null, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("hold-expiry-batch-size");
  }
}
