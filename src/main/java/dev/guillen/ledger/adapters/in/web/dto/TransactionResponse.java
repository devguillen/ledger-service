package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.application.transaction.TransactionDetails;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Postings are signed minor units: credits positive, debits negative; they sum to zero. */
public record TransactionResponse(
    UUID id,
    String type,
    String currency,
    String description,
    UUID reversesTransactionId,
    UUID reversedByTransactionId,
    List<PostingResponse> postings,
    Instant createdAt) {

  public record PostingResponse(UUID accountId, long amount) {}

  public static TransactionResponse from(TransactionDetails details) {
    LedgerTransaction tx = details.transaction();
    return new TransactionResponse(
        tx.id().value(),
        tx.type().name(),
        tx.currency().name(),
        tx.description(),
        tx.reverses() == null ? null : tx.reverses().value(),
        details.reversedBy() == null ? null : details.reversedBy().value(),
        tx.postings().stream()
            .map(p -> new PostingResponse(p.accountId().value(), p.amount()))
            .toList(),
        tx.createdAt());
  }
}
