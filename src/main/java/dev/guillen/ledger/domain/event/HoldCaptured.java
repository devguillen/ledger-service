package dev.guillen.ledger.domain.event;

import dev.guillen.ledger.domain.CurrencyCode;
import java.time.Instant;
import java.util.UUID;

public record HoldCaptured(
    UUID holdId,
    UUID accountId,
    UUID destinationAccountId,
    CurrencyCode currency,
    long amount,
    long capturedAmount,
    UUID captureTransactionId,
    String capturedBy,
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
