package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.application.account.StatementEntry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A page of entries, newest first; {@code nextCursor} is null on the last page. */
public record StatementResponse(List<Item> items, String nextCursor) {

  public record Item(
      UUID transactionId,
      String type,
      long amount,
      long balanceAfter,
      String description,
      Instant createdAt) {

    public static Item from(StatementEntry entry) {
      return new Item(
          entry.transactionId().value(),
          entry.type().name(),
          entry.amount(),
          entry.balanceAfter(),
          entry.description(),
          entry.createdAt());
    }
  }
}
