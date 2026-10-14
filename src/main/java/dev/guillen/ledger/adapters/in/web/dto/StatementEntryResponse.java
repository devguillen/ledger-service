package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.application.account.StatementEntry;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One line of a statement: a posting and the account balance right after it. */
public record StatementEntryResponse(
    UUID transactionId,
    String type,
    long amount,
    long balanceAfter,
    @Nullable String description,
    Instant createdAt) {

  public static StatementEntryResponse from(StatementEntry entry) {
    return new StatementEntryResponse(
        entry.transactionId().value(),
        entry.type().name(),
        entry.amount(),
        entry.balanceAfter(),
        entry.description(),
        entry.createdAt());
  }
}
