package dev.guillen.ledger.application.idempotency;

import java.time.Instant;
import java.util.UUID;

/** A stored idempotency key; the resource fields are null until the operation completes. */
public record IdempotencyRecord(
    String callerId,
    String key,
    String fingerprint,
    ResourceType resourceType,
    UUID resourceId,
    Instant createdAt) {}
