package dev.guillen.ledger.domain.event;

import dev.guillen.ledger.domain.CurrencyCode;
import java.time.Instant;
import java.util.UUID;

public record HoldVoided(
    UUID holdId,
    UUID accountId,
    CurrencyCode currency,
    long amount,
    String voidedBy,
    Instant occurredAt)
    implements DomainEvent {

  @Override
  public String aggregateType() {
    return "HOLD";
  }

  @Override
  public UUID aggregateId() {
    return holdId;
  }
}
