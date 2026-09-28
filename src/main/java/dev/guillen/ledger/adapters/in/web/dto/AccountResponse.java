package dev.guillen.ledger.adapters.in.web.dto;

import dev.guillen.ledger.domain.account.Account;
import java.time.Instant;
import java.util.UUID;

/** Amounts are integer minor units of {@code currency}. */
public record AccountResponse(
    UUID id,
    String ownerId,
    String type,
    String currency,
    long balance,
    long availableBalance,
    long heldAmount,
    Instant createdAt) {

  public static AccountResponse from(Account account) {
    return new AccountResponse(
        account.id().value(),
        account.ownerId(),
        account.type().name(),
        account.currency().name(),
        account.balance(),
        account.availableBalance(),
        account.heldAmount(),
        account.createdAt());
  }
}
