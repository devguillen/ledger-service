package dev.guillen.ledger.application.idempotency;

/** The outcome of an idempotent operation; {@code replayed} is true for a repeated request. */
public record IdempotentResult<T>(T value, boolean replayed) {}
