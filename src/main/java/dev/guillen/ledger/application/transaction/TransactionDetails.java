package dev.guillen.ledger.application.transaction;

import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;

/** A transaction plus derived facts; {@code reversedBy} is null until it is reversed. */
public record TransactionDetails(LedgerTransaction transaction, TransactionId reversedBy) {}
