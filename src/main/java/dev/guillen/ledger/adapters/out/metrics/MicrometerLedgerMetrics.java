package dev.guillen.ledger.adapters.out.metrics;

import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.domain.transaction.TransactionType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

@Component
class MicrometerLedgerMetrics implements LedgerMetrics {

  private final Map<TransactionType, Counter> posted = new EnumMap<>(TransactionType.class);
  private final MeterRegistry registry;
  private final AtomicInteger reconciliationMismatches = new AtomicInteger();

  MicrometerLedgerMetrics(MeterRegistry registry) {
    this.registry = registry;
    Gauge.builder("ledger.reconciliation.mismatches", reconciliationMismatches, AtomicInteger::get)
        .description("Invariant violations found by the latest reconciliation run")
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
  public void reconciliationMismatches(int count) {
    reconciliationMismatches.set(count);
  }
}
