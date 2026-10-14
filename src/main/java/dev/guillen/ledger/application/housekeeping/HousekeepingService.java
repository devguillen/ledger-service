package dev.guillen.ledger.application.housekeeping;

import dev.guillen.ledger.application.port.IdempotencyRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Retention policies for operational data that is not part of the ledger itself. */
public final class HousekeepingService {

  private final IdempotencyRepository idempotencyKeys;
  private final Clock clock;
  private final Duration idempotencyRetention;
  private final int batchSize;

  public HousekeepingService(
      IdempotencyRepository idempotencyKeys,
      Clock clock,
      Duration idempotencyRetention,
      int batchSize) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("The purge batch size must be at least 1: " + batchSize);
    }
    this.idempotencyKeys = idempotencyKeys;
    this.clock = clock;
    this.idempotencyRetention = idempotencyRetention;
    this.batchSize = batchSize;
  }

  /**
   * Forgets idempotency keys older than the retention window; a retry after that window is treated
   * as a new request. Deletes in bounded batches, so a backlog that built up while the job was not
   * running never outgrows one statement and is always worked off.
   */
  public int purgeExpiredIdempotencyKeys() {
    Instant cutoff = clock.instant().minus(idempotencyRetention);
    int total = 0;
    int deleted;
    do {
      deleted = idempotencyKeys.deleteCreatedBefore(cutoff, batchSize);
      total += deleted;
    } while (deleted == batchSize);
    return total;
  }
}
