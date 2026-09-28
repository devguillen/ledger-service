package dev.guillen.ledger.application.idempotency;

import java.util.Objects;

/**
 * A client's retry token. {@code fingerprint} identifies the request (method, path and body) so a
 * key cannot be silently reused for a different operation.
 */
public record IdempotencyRequest(String callerId, String key, String fingerprint) {

  public IdempotencyRequest {
    Objects.requireNonNull(callerId, "callerId");
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(fingerprint, "fingerprint");
  }
}
