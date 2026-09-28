package dev.guillen.ledger.domain.event;

import java.time.Instant;
import java.util.UUID;

/** Something that happened in the ledger, published to other systems via the outbox. */
public sealed interface DomainEvent
    permits AccountOpened,
        TransactionPosted,
        HoldAuthorized,
        HoldCaptured,
        HoldVoided,
        HoldExpired {

  String aggregateType();

  UUID aggregateId();

  Instant occurredAt();

  default String eventType() {
    return getClass().getSimpleName();
  }
}
