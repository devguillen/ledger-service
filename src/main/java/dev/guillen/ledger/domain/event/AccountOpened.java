package dev.guillen.ledger.domain.event;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.account.Account;
import java.time.Instant;
import java.util.UUID;

public record AccountOpened(
    UUID accountId, String ownerId, CurrencyCode currency, Instant occurredAt)
    implements DomainEvent {

  public static AccountOpened of(Account account) {
    return new AccountOpened(
        account.id().value(), account.ownerId(), account.currency(), account.createdAt());
  }

  @Override
  public String aggregateType() {
    return "ACCOUNT";
  }

  @Override
  public UUID aggregateId() {
    return accountId;
  }
}
