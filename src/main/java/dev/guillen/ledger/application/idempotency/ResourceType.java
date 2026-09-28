package dev.guillen.ledger.application.idempotency;

/** The kind of resource an idempotent request created or acted on. */
public enum ResourceType {
  ACCOUNT,
  TRANSACTION,
  HOLD
}
