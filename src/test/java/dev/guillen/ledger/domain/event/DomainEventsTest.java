package dev.guillen.ledger.domain.event;

import static dev.guillen.ledger.domain.Fixtures.ACTOR;
import static dev.guillen.ledger.domain.Fixtures.NOW;
import static dev.guillen.ledger.domain.Fixtures.brl;
import static dev.guillen.ledger.domain.Fixtures.customer;
import static dev.guillen.ledger.domain.Fixtures.txId;
import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Events are the contract with other systems: every field must come from the right place. */
class DomainEventsTest {

  private final Account payer = customer(CurrencyCode.BRL, 10_000);
  private final Account merchant = customer("merchant", CurrencyCode.BRL, 0, 0);

  @Test
  void anAccountOpenedEventDescribesTheNewAccount() {
    Account account =
        Account.openCustomer(new AccountId(UUID.randomUUID()), "alice", CurrencyCode.EUR, NOW);

    AccountOpened event = AccountOpened.of(account);

    assertThat(event)
        .isEqualTo(
            new AccountOpened(
                account.id().value(), "alice", CurrencyCode.EUR, account.createdAt()));
    assertThat(event.aggregateType()).isEqualTo("ACCOUNT");
    assertThat(event.aggregateId()).isEqualTo(account.id().value());
    assertThat(event.eventType()).isEqualTo("AccountOpened");
  }

  @Test
  void aTransactionPostedEventCarriesThePostingsAndTheAuthor() {
    LedgerTransaction transfer =
        LedgerTransaction.transfer(txId(), ACTOR, payer, merchant, brl(300), "rent", NOW);

    TransactionPosted event = TransactionPosted.of(transfer);

    assertThat(event.transactionId()).isEqualTo(transfer.id().value());
    assertThat(event.type()).isEqualTo(TransactionType.TRANSFER);
    assertThat(event.currency()).isEqualTo(CurrencyCode.BRL);
    assertThat(event.postings())
        .containsExactly(
            new TransactionPosted.PostingData(payer.id().value(), -300),
            new TransactionPosted.PostingData(merchant.id().value(), 300));
    assertThat(event.reversesTransactionId()).isNull();
    assertThat(event.description()).isEqualTo("rent");
    assertThat(event.initiatedBy()).isEqualTo(ACTOR.subject());
    assertThat(event.occurredAt()).isEqualTo(NOW);
    assertThat(event.aggregateType()).isEqualTo("TRANSACTION");
    assertThat(event.aggregateId()).isEqualTo(transfer.id().value());
    assertThat(event.eventType()).isEqualTo("TransactionPosted");
  }

  @Test
  void aReversalEventPointsAtTheTransactionItUndoes() {
    LedgerTransaction transfer =
        LedgerTransaction.transfer(txId(), ACTOR, payer, merchant, brl(300), null, NOW);
    LedgerTransaction reversal = transfer.reverse(txId(), new Actor("ops"), "duplicate", NOW);

    TransactionPosted event = TransactionPosted.of(reversal);

    assertThat(event.reversesTransactionId()).isEqualTo(transfer.id().value());
    assertThat(event.initiatedBy()).isEqualTo("ops");
  }

  @Test
  void holdEventsFollowTheHoldThroughItsLife() {
    Actor authorizer = new Actor("ops-1");
    Actor capturer = new Actor("ops-2");
    Hold captured = authorize(authorizer);
    var capture = captured.capture(capturer, 400, txId(), payer, merchant, NOW.plusSeconds(1));
    Hold voided = authorize(authorizer);
    voided.voidHold(capturer, payer, NOW.plusSeconds(2));
    Hold expired = authorize(authorizer);
    expired.expire(payer, NOW.plus(Duration.ofHours(1)));

    HoldAuthorized authorized = HoldEvents.authorized(authorize(authorizer));
    assertThat(authorized.authorizedBy()).isEqualTo("ops-1");
    assertThat(authorized.amount()).isEqualTo(1_000);
    assertThat(authorized.destinationAccountId()).isEqualTo(merchant.id().value());
    assertThat(authorized.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));

    HoldCaptured capturedEvent = HoldEvents.captured(captured);
    assertThat(capturedEvent.capturedAmount()).isEqualTo(400);
    assertThat(capturedEvent.captureTransactionId()).isEqualTo(capture.id().value());
    assertThat(capturedEvent.capturedBy()).isEqualTo("ops-2");

    HoldVoided voidedEvent = HoldEvents.voided(voided);
    assertThat(voidedEvent.voidedBy()).isEqualTo("ops-2");
    assertThat(voidedEvent.amount()).isEqualTo(1_000);

    HoldExpired expiredEvent = HoldEvents.expired(expired);
    assertThat(expiredEvent.occurredAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));

    for (DomainEvent event :
        new DomainEvent[] {authorized, capturedEvent, voidedEvent, expiredEvent}) {
      assertThat(event.aggregateType()).isEqualTo("HOLD");
      assertThat(event.aggregateId()).isNotNull();
    }
    assertThat(capturedEvent.aggregateId()).isEqualTo(captured.id().value());
    assertThat(voidedEvent.aggregateId()).isEqualTo(voided.id().value());
    assertThat(expiredEvent.aggregateId()).isEqualTo(expired.id().value());
    assertThat(expiredEvent.eventType()).isEqualTo("HoldExpired");
  }

  private Hold authorize(Actor by) {
    return Hold.authorize(
        new HoldId(UUID.randomUUID()), by, payer, merchant, brl(1_000), Duration.ofHours(1), NOW);
  }
}
