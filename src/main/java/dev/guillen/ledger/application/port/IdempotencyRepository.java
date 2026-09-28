package dev.guillen.ledger.application.port;

import dev.guillen.ledger.application.idempotency.IdempotencyRecord;
import dev.guillen.ledger.application.idempotency.ResourceType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyRepository {

  /**
   * Claims a key for the current transaction. Returns false if it already exists; if another
   * transaction holds an uncommitted claim, blocks until that transaction finishes.
   */
  boolean tryInsert(String callerId, String key, String fingerprint, Instant now);

  Optional<IdempotencyRecord> find(String callerId, String key);

  void complete(String callerId, String key, ResourceType type, UUID resourceId);

  int deleteCreatedBefore(Instant cutoff);
}
