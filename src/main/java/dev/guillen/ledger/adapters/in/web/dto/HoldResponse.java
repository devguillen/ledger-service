package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.domain.hold.Hold;
import java.time.Instant;
import java.util.UUID;

/** {@code closedBy} is whoever captured or voided the hold, {@code system} for an expiry. */
public record HoldResponse(
    UUID id,
    UUID accountId,
    UUID destinationAccountId,
    String currency,
    long amount,
    String status,
    Instant expiresAt,
    Long capturedAmount,
    UUID captureTransactionId,
    String authorizedBy,
    String closedBy,
    Instant createdAt,
    Instant updatedAt) {

  public static HoldResponse from(Hold hold) {
    return new HoldResponse(
        hold.id().value(),
        hold.accountId().value(),
        hold.destinationAccountId().value(),
        hold.currency().name(),
        hold.amount(),
        hold.status().name(),
        hold.expiresAt(),
        hold.capturedAmount(),
        hold.captureTransactionId() == null ? null : hold.captureTransactionId().value(),
        hold.authorizedBy().subject(),
        hold.closedBy() == null ? null : hold.closedBy().subject(),
        hold.createdAt(),
        hold.updatedAt());
  }
}
