package dev.guillen.ledger.adapters.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * The outbox backlog as last observed by the relay (every poll interval). The gauge reads memory
 * only, so a Prometheus scrape never needs a database connection, and metrics stay available while
 * the pool is exhausted, which is exactly when they matter.
 */
@Component
class OutboxBacklog {

  private final AtomicLong pending = new AtomicLong();

  OutboxBacklog(MeterRegistry meters) {
    Gauge.builder("ledger.outbox.pending", pending, AtomicLong::get)
        .description("Outbox events committed but not yet published (as of the last relay run)")
        .register(meters);
  }

  void observed(long count) {
    pending.set(count);
  }
}
