package dev.guillen.ledger.domain.event;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A transaction was committed to the ledger. Covers every type, including reversals. */
public record TransactionPosted(
    UUID transactionId,
    TransactionType type,
    CurrencyCode currency,
    List<PostingData> postings,
    UUID reversesTransactionId,
    String description,
    String initiatedBy,
    Instant occurredAt)
    implements DomainEvent {

  public record PostingData(UUID accountId, long amount) {}

  public static TransactionPosted of(LedgerTransaction tx) {
    return new TransactionPosted(
        tx.id().value(),
        tx.type(),
        tx.currency(),
        tx.postings().stream()
            .map(p -> new PostingData(p.accountId().value(), p.amount()))
            .toList(),
        tx.reverses() == null ? null : tx.reverses().value(),
        tx.description(),
        tx.initiatedBy().subject(),
        tx.createdAt());
  }

  @Override
  public String aggregateType() {
    return "TRANSACTION";
  }

  @Override
  public UUID aggregateId() {
    return transactionId;
  }
}
