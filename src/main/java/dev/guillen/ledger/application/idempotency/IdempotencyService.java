package dev.guillen.ledger.application.idempotency;

import dev.guillen.ledger.application.port.IdempotencyRepository;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Makes an operation safe to retry. The key is claimed in the same database transaction as the
 * operation, so the key and its effects commit or roll back together: a failed request leaves no
 * key behind and can be retried with the same key.
 */
public final class IdempotencyService {

  private final IdempotencyRepository repository;
  private final Clock clock;

  public IdempotencyService(IdempotencyRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  /**
   * Must run inside a database transaction.
   *
   * @param action performs the operation and returns the id of the resource it created or changed
   * @param loader loads the current representation of that resource
   */
  public <T> IdempotentResult<T> execute(
      IdempotencyRequest request,
      ResourceType type,
      Supplier<UUID> action,
      Function<UUID, T> loader) {
    if (repository.tryInsert(
        request.callerId(), request.key(), request.fingerprint(), clock.instant())) {
      UUID resourceId = action.get();
      repository.complete(request.callerId(), request.key(), type, resourceId);
      return new IdempotentResult<>(loader.apply(resourceId), false);
    }

    IdempotencyRecord existing =
        repository
            .find(request.callerId(), request.key())
            .orElseThrow(() -> new IllegalStateException("Claimed key vanished: " + request.key()));
    if (existing.resourceId() == null || existing.resourceType() == null) {
      throw new IllegalStateException(
          "Committed idempotency key without a resource: " + request.key());
    }
    if (!existing.fingerprint().equals(request.fingerprint()) || existing.resourceType() != type) {
      throw new LedgerException(
          ErrorCode.IDEMPOTENCY_KEY_REUSED,
          "Idempotency key '" + request.key() + "' was already used for a different request");
    }
    return new IdempotentResult<>(loader.apply(existing.resourceId()), true);
  }
}
