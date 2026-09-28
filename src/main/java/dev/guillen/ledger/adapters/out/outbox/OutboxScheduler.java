package dev.guillen.ledger.adapters.out.outbox;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Drives the relay: drains full batches back to back, then waits for the poll interval. */
@Component
@ConditionalOnProperty(name = "ledger.jobs.enabled", havingValue = "true", matchIfMissing = true)
class OutboxScheduler {

  private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);

  private final OutboxRelay relay;
  private final OutboxHousekeeping housekeeping;
  private final OutboxProperties properties;
  private final Clock clock;

  OutboxScheduler(
      OutboxRelay relay,
      OutboxHousekeeping housekeeping,
      OutboxProperties properties,
      Clock clock) {
    this.relay = relay;
    this.housekeeping = housekeeping;
    this.properties = properties;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval:500ms}")
  void relay() {
    int published;
    do {
      published = relay.relayBatch();
    } while (published == properties.batchSize());
  }

  @Scheduled(
      fixedDelayString = "${ledger.jobs.housekeeping-interval:1h}",
      initialDelayString = "${ledger.jobs.housekeeping-initial-delay:1m}")
  void purgePublished() {
    int purged = housekeeping.purgePublishedBefore(clock.instant().minus(properties.retention()));
    log.info("Purged {} published outbox events", purged);
  }
}
