package dev.guillen.ledger.domain.event;

import dev.guillen.ledger.domain.hold.Hold;

/** Factories for the hold lifecycle events. */
public final class HoldEvents {

  private HoldEvents() {}

  public static HoldAuthorized authorized(Hold hold) {
    return new HoldAuthorized(
        hold.id().value(),
        hold.accountId().value(),
        hold.destinationAccountId().value(),
        hold.currency(),
        hold.amount(),
        hold.expiresAt(),
        hold.authorizedBy().subject(),
        hold.updatedAt());
  }

  public static HoldCaptured captured(Hold hold) {
    return new HoldCaptured(
        hold.id().value(),
        hold.accountId().value(),
        hold.destinationAccountId().value(),
        hold.currency(),
        hold.amount(),
        hold.capturedAmount(),
        hold.captureTransactionId().value(),
        hold.closedBy().subject(),
        hold.updatedAt());
  }

  public static HoldVoided voided(Hold hold) {
    return new HoldVoided(
        hold.id().value(),
        hold.accountId().value(),
        hold.currency(),
        hold.amount(),
        hold.closedBy().subject(),
        hold.updatedAt());
  }

  public static HoldExpired expired(Hold hold) {
    return new HoldExpired(
        hold.id().value(),
        hold.accountId().value(),
        hold.currency(),
        hold.amount(),
        hold.updatedAt());
  }
}
