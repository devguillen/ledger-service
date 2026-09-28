package dev.guillen.ledger.application.housekeeping;

import dev.guillen.ledger.application.port.IdempotencyRepository;
import java.time.Clock;
import java.time.Duration;

/** Retention policies for operational data that is not part of the ledger itself. */
public final class HousekeepingService {

  private final IdempotencyRepository idempotencyKeys;
  private final Clock clock;
  private final Duration idempotencyRetention;

  public HousekeepingService(
      IdempotencyRepository idempotencyKeys, Clock clock, Duration idempotencyRetention) {
    this.idempotencyKeys = idempotencyKeys;
    this.clock = clock;
    this.idempotencyRetention = idempotencyRetention;
  }

  /**
   * Forgets idempotency keys older than the retention window; a retry after that window is treated
   * as a new request.
   */
  public int purgeExpiredIdempotencyKeys() {
    return idempotencyKeys.deleteCreatedBefore(clock.instant().minus(idempotencyRetention));
  }
}
