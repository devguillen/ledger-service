package dev.guillen.ledger.adapters.in.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.guillen.ledger.application.transaction.TransactionDetails;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Postings are signed minor units: credits positive, debits negative; they sum to zero. {@code
 * initiatedBy} (the audit trail) is present for operators only, so customers never learn who acted
 * on their account or who sent them money.
 */
public record TransactionResponse(
    UUID id,
    String type,
    String currency,
    @Nullable String description,
    @Nullable UUID reversesTransactionId,
    @Nullable UUID reversedByTransactionId,
    List<PostingResponse> postings,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String initiatedBy,
    Instant createdAt) {

  public record PostingResponse(UUID accountId, long amount) {}

  public static TransactionResponse from(TransactionDetails details, boolean showInitiator) {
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
        showInitiator ? tx.initiatedBy().subject() : null,
        tx.createdAt());
  }
}
