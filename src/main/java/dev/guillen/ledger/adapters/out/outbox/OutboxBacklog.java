package dev.guillen.ledger.adapters.out.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * The outbox as last observed by this replica's relay (every poll interval, whether or not it is
 * the one publishing). The gauges read memory only, so a Prometheus scrape never needs a database
 * connection, and metrics stay available while the pool is exhausted, which is exactly when they
 * matter.
 *
 * <ul>
 *   <li>{@code ledger.outbox.pending}: events committed but not yet published;
 *   <li>{@code ledger.outbox.oldest.age}: how long the event at the head of the queue has waited,
 *       computed at scrape time, so it keeps growing while nothing publishes, whatever the reason
 *       (Kafka down, or a publisher whose session hangs on to the relay lock);
 *   <li>{@code ledger.outbox.observed.timestamp}: when the relay last ran here, so an alert notices
 *       a relay that stopped running.
 * </ul>
 *
 * A replica that never ran the relay reports no backlog and no age at all (NaN), not zero.
 */
@Component
class OutboxBacklog {

  private static final long NEVER = -1;
  private static final long EMPTY = Long.MIN_VALUE;

  private final Clock clock;
  private final AtomicLong pending = new AtomicLong(NEVER);
  private final AtomicLong oldestCreatedAtMillis = new AtomicLong(NEVER);
  private final AtomicLong observedAtEpochSecond = new AtomicLong();

  OutboxBacklog(MeterRegistry meters, Clock clock) {
    this.clock = clock;
    Gauge.builder("ledger.outbox.pending", pending, OutboxBacklog::valueOrUnknown)
        .description("Outbox events committed but not yet published (as of the last relay run)")
        .register(meters);
    Gauge.builder("ledger.outbox.oldest.age", this, OutboxBacklog::oldestAgeSeconds)
        .description("How long the oldest unpublished outbox event has waited")
        .baseUnit("seconds")
        .register(meters);
    Gauge.builder("ledger.outbox.observed.timestamp", observedAtEpochSecond, AtomicLong::get)
        .description("When this replica's relay last ran and observed the backlog (0 = never)")
        .baseUnit("seconds")
        .register(meters);
  }

  /** {@code oldest} is the creation time of the event at the head of the queue; null if none. */
  void observed(long count, Instant oldest) {
    pending.set(count);
    oldestCreatedAtMillis.set(oldest == null ? EMPTY : oldest.toEpochMilli());
    observedAtEpochSecond.set(clock.instant().getEpochSecond());
  }

  private double oldestAgeSeconds() {
    long oldest = oldestCreatedAtMillis.get();
    if (oldest == NEVER) {
      return Double.NaN;
    }
    if (oldest == EMPTY) {
      return 0;
    }
    return Math.max(0, clock.millis() - oldest) / 1000.0;
  }

  private static double valueOrUnknown(AtomicLong pending) {
    long value = pending.get();
    return value == NEVER ? Double.NaN : value;
  }
}
