package dev.guillen.ledger.adapters.out.metrics;

import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.domain.transaction.TransactionType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Business metrics. The reconciliation gauges report the last completed run on any replica (the
 * replica that ran it sets them at once, the others within one interval), and say "unknown" (NaN,
 * and a completion time of 0) until this replica has seen one. The completion time lets an alert
 * notice runs that stopped finishing: a stale "0 mismatches" would hide exactly the drift
 * reconciliation exists to catch.
 */
@Component
class MicrometerLedgerMetrics implements LedgerMetrics {

  private static final long NEVER = -1;

  private final Map<TransactionType, Counter> posted = new EnumMap<>(TransactionType.class);
  private final MeterRegistry registry;
  private final AtomicLong reconciliationMismatches = new AtomicLong(NEVER);
  private final AtomicLong reconciliationCompletedAt = new AtomicLong();

  MicrometerLedgerMetrics(MeterRegistry registry) {
    this.registry = registry;
    Gauge.builder(
            "ledger.reconciliation.mismatches",
            reconciliationMismatches,
            MicrometerLedgerMetrics::valueOrUnknown)
        .description("Invariant violations found by the latest completed reconciliation run")
        .register(registry);
    Gauge.builder(
            "ledger.reconciliation.completed.timestamp", reconciliationCompletedAt, AtomicLong::get)
        .description("When the latest reconciliation run completed, on any replica (0 = unknown)")
        .baseUnit("seconds")
        .register(registry);
    for (TransactionType type : TransactionType.values()) {
      posted.put(
          type,
          Counter.builder("ledger.transactions.posted")
              .description("Ledger transactions committed, by type")
              .tag("type", type.name())
              .register(registry));
    }
  }

  @Override
  public void transactionPosted(TransactionType type) {
    posted.get(type).increment();
  }

  @Override
  public void holdEvent(String event, int count) {
    Counter.builder("ledger.holds")
        .description("Hold lifecycle transitions, by event")
        .tag("event", event)
        .register(registry)
        .increment(count);
  }

  @Override
  public void reconciliationCompleted(int mismatches, Instant completedAt) {
    reconciliationMismatches.set(mismatches);
    reconciliationCompletedAt.set(completedAt.getEpochSecond());
  }

  private static double valueOrUnknown(AtomicLong value) {
    long current = value.get();
    return current == NEVER ? Double.NaN : current;
  }
}
