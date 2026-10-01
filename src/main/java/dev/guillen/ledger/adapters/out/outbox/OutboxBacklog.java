package dev.guillen.ledger.adapters.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * The outbox backlog as last observed by the relay (every poll interval). The gauges read memory
 * only, so a Prometheus scrape never needs a database connection, and metrics stay available while
 * the pool is exhausted, which is exactly when they matter.
 *
 * <p>Because the value is only as fresh as the relay's last run, the time of that run is exported
 * too: an alert on its age catches a relay that stopped running, which a stale backlog of zero
 * would hide. A replica that never ran the relay reports no backlog at all (NaN), not zero.
 */
@Component
class OutboxBacklog {

  private static final long NEVER = -1;

  private final Clock clock;
  private final AtomicLong pending = new AtomicLong(NEVER);
  private final AtomicLong observedAtEpochSecond = new AtomicLong();

  OutboxBacklog(MeterRegistry meters, Clock clock) {
    this.clock = clock;
    Gauge.builder("ledger.outbox.pending", pending, OutboxBacklog::valueOrUnknown)
        .description("Outbox events committed but not yet published (as of the last relay run)")
        .register(meters);
    Gauge.builder("ledger.outbox.observed.timestamp", observedAtEpochSecond, AtomicLong::get)
        .description("When this replica's relay last ran and observed the backlog (0 = never)")
        .baseUnit("seconds")
        .register(meters);
  }

  void observed(long count) {
    pending.set(count);
    observedAtEpochSecond.set(clock.instant().getEpochSecond());
  }

  private static double valueOrUnknown(AtomicLong pending) {
    long value = pending.get();
    return value == NEVER ? Double.NaN : value;
  }
}
