package dev.guillen.ledger.application.account;

import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Instant;

/** One line of an account statement. {@code seq} is the global posting order used for paging. */
public record StatementEntry(
    long seq,
    TransactionId transactionId,
    TransactionType type,
    long amount,
    long balanceAfter,
    String description,
    Instant createdAt) {}
