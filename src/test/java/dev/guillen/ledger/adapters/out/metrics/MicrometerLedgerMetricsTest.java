package dev.guillen.ledger.adapters.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class MicrometerLedgerMetricsTest {

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final MicrometerLedgerMetrics metrics = new MicrometerLedgerMetrics(meters);

  /** A replica whose reconciliation never finished must not look like a consistent ledger. */
  @Test
  void reconciliationIsUnknownUntilARunCompletes() {
    assertThat(gauge("ledger.reconciliation.mismatches")).isNaN();
    assertThat(gauge("ledger.reconciliation.completed.timestamp")).isZero();
  }

  /** The completion time lets an alert notice a reconciliation that stopped finishing. */
  @Test
  void aCompletedRunReportsItsMismatchesAndWhenItFinished() {
    Instant finished = Instant.parse("2026-10-14T12:00:00Z");

    metrics.reconciliationCompleted(2, finished);

    assertThat(gauge("ledger.reconciliation.mismatches")).isEqualTo(2);
    assertThat(gauge("ledger.reconciliation.completed.timestamp"))
        .isEqualTo(finished.getEpochSecond());
  }

  private double gauge(String name) {
    return meters.get(name).gauge().value();
  }
}
