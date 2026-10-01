package dev.guillen.ledger.domain.event;

import dev.guillen.ledger.domain.CurrencyCode;
import java.time.Instant;
import java.util.UUID;

public record HoldAuthorized(
    UUID holdId,
    UUID accountId,
    UUID destinationAccountId,
    CurrencyCode currency,
    long amount,
    Instant expiresAt,
    String authorizedBy,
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
