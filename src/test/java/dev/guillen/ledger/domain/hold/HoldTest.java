package dev.guillen.ledger.domain.hold;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static dev.guillen.ledger.domain.Fixtures.ACTOR;
import static dev.guillen.ledger.domain.Fixtures.NOW;
import static dev.guillen.ledger.domain.Fixtures.brl;
import static dev.guillen.ledger.domain.Fixtures.customer;
import static dev.guillen.ledger.domain.Fixtures.settlement;
import static dev.guillen.ledger.domain.Fixtures.txId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.Ledger;
import dev.guillen.ledger.domain.transaction.Posting;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HoldTest {

  private static final Duration ONE_HOUR = Duration.ofHours(1);

  private final Account payer = customer(CurrencyCode.BRL, 10_000);
  private final Account merchant = customer("merchant", CurrencyCode.BRL, 0, 0);

  @Test
  void authorizingReservesFundsWithoutMovingThem() {
    var id = holdId();

    Hold hold = Hold.authorize(id, ACTOR, payer, merchant, brl(4_000), ONE_HOUR, NOW);

    assertThat(hold.id()).isEqualTo(id);
    assertThat(hold.status()).isEqualTo(HoldStatus.ACTIVE);
    assertThat(hold.accountId()).isEqualTo(payer.id());
    assertThat(hold.destinationAccountId()).isEqualTo(merchant.id());
    assertThat(hold.currency()).isEqualTo(CurrencyCode.BRL);
    assertThat(hold.amount()).isEqualTo(4_000);
    assertThat(hold.expiresAt()).isEqualTo(NOW.plus(ONE_HOUR));
    assertThat(hold.createdAt()).isEqualTo(NOW);
    assertThat(hold.updatedAt()).isEqualTo(NOW);
    assertThat(hold.capturedAmount()).isNull();
    assertThat(hold.captureTransactionId()).isNull();
    assertThat(payer.balance()).isEqualTo(10_000);
    assertThat(payer.availableBalance()).isEqualTo(6_000);
  }

  @Test
  void cannotAuthorizeMoreThanIsAvailable() {
    assertRejected(
        () -> Hold.authorize(holdId(), ACTOR, payer, merchant, brl(10_001), ONE_HOUR, NOW),
        ErrorCode.INSUFFICIENT_FUNDS);
  }

  @Test
  void sourceAndDestinationMustDiffer() {
    assertRejected(
        () -> Hold.authorize(holdId(), ACTOR, payer, payer, brl(1), ONE_HOUR, NOW),
        ErrorCode.SAME_ACCOUNT);
  }

  @Test
  void bothAccountsMustBeCustomers() {
    Account system = settlement(CurrencyCode.BRL);

    assertRejected(
        () -> Hold.authorize(holdId(), ACTOR, payer, system, brl(1), ONE_HOUR, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
    assertRejected(
        () -> Hold.authorize(holdId(), ACTOR, system, merchant, brl(1), ONE_HOUR, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void currenciesMustMatch() {
    Account dollars = customer("merchant", CurrencyCode.USD, 0, 0);

    assertRejected(
        () -> Hold.authorize(holdId(), ACTOR, payer, dollars, brl(1), ONE_HOUR, NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }

  @Test
  void timeToLiveMustBeBetweenOneMinuteAndSevenDays() {
    assertRejected(
        () -> Hold.authorize(holdId(), ACTOR, payer, merchant, brl(1), Duration.ofSeconds(59), NOW),
        ErrorCode.VALIDATION_FAILED);
    assertRejected(
        () ->
            Hold.authorize(
                holdId(), ACTOR, payer, merchant, brl(1), Duration.ofDays(7).plusSeconds(1), NOW),
        ErrorCode.VALIDATION_FAILED);

    assertThat(
            Hold.authorize(holdId(), ACTOR, payer, merchant, brl(1), Duration.ofSeconds(60), NOW))
        .isNotNull();
    assertThat(Hold.authorize(holdId(), ACTOR, payer, merchant, brl(1), Duration.ofDays(7), NOW))
        .isNotNull();
  }

  @Test
  void fullCaptureMovesTheHeldMoneyToTheDestination() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(4_000), ONE_HOUR, NOW);
    var captureId = txId();
    var later = NOW.plusSeconds(30);

    var tx = hold.capture(ACTOR, 4_000, captureId, payer, merchant, later);
    Ledger.post(tx, accounts());

    assertThat(tx.id()).isEqualTo(captureId);
    assertThat(tx.type()).isEqualTo(TransactionType.HOLD_CAPTURE);
    assertThat(tx.postings())
        .containsExactly(new Posting(payer.id(), -4_000), new Posting(merchant.id(), 4_000));
    assertThat(hold.status()).isEqualTo(HoldStatus.CAPTURED);
    assertThat(hold.capturedAmount()).isEqualTo(4_000);
    assertThat(hold.captureTransactionId()).isEqualTo(captureId);
    assertThat(hold.updatedAt()).isEqualTo(later);
    assertThat(payer.balance()).isEqualTo(6_000);
    assertThat(payer.heldAmount()).isZero();
    assertThat(merchant.balance()).isEqualTo(4_000);
  }

  @Test
  void partialCaptureReleasesTheRemainder() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    Ledger.post(hold.capture(ACTOR, 30, txId(), payer, merchant, NOW), accounts());

    assertThat(hold.capturedAmount()).isEqualTo(30);
    assertThat(payer.balance()).isEqualTo(9_970);
    assertThat(payer.heldAmount()).isZero();
    assertThat(payer.availableBalance()).isEqualTo(9_970);
  }

  @Test
  void cannotCaptureMoreThanWasAuthorized() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    assertRejected(
        () -> hold.capture(ACTOR, 101, txId(), payer, merchant, NOW),
        ErrorCode.CAPTURE_EXCEEDS_HOLD);
    assertThat(hold.status()).isEqualTo(HoldStatus.ACTIVE);
    assertThat(payer.heldAmount()).isEqualTo(100);
  }

  @Test
  void captureAmountMustBePositive() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    assertRejected(
        () -> hold.capture(ACTOR, 0, txId(), payer, merchant, NOW), ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void aHoldIsCapturedAtMostOnce() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    Ledger.post(hold.capture(ACTOR, 100, txId(), payer, merchant, NOW), accounts());

    assertRejected(
        () -> hold.capture(ACTOR, 100, txId(), payer, merchant, NOW), ErrorCode.HOLD_NOT_ACTIVE);
  }

  @Test
  void captureAtOrAfterExpiryFailsEvenBeforeTheSweeperRuns() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    assertRejected(
        () -> hold.capture(ACTOR, 100, txId(), payer, merchant, NOW.plus(ONE_HOUR)),
        ErrorCode.HOLD_EXPIRED);
    assertThat(hold.status()).isEqualTo(HoldStatus.ACTIVE);
    assertThat(payer.heldAmount()).isEqualTo(100);
  }

  @Test
  void captureAfterTheSweeperExpiredTheHoldIsStillReportedAsExpired() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    hold.expire(payer, NOW.plus(ONE_HOUR));

    assertRejected(
        () -> hold.capture(ACTOR, 100, txId(), payer, merchant, NOW.plus(ONE_HOUR)),
        ErrorCode.HOLD_EXPIRED);
  }

  @Test
  void voidAtOrAfterExpiryIsReportedAsExpiredWhetherOrNotTheSweeperRan() {
    Hold unswept = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    Hold swept = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    swept.expire(payer, NOW.plus(ONE_HOUR));

    assertRejected(
        () -> unswept.voidHold(ACTOR, payer, NOW.plus(ONE_HOUR)), ErrorCode.HOLD_EXPIRED);
    assertRejected(() -> swept.voidHold(ACTOR, payer, NOW.plus(ONE_HOUR)), ErrorCode.HOLD_EXPIRED);
    assertThat(unswept.status()).isEqualTo(HoldStatus.ACTIVE);
  }

  @Test
  void voidingReleasesTheFunds() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    hold.voidHold(ACTOR, payer, NOW.plusSeconds(5));

    assertThat(hold.status()).isEqualTo(HoldStatus.VOIDED);
    assertThat(hold.updatedAt()).isEqualTo(NOW.plusSeconds(5));
    assertThat(payer.availableBalance()).isEqualTo(10_000);
  }

  @Test
  void cannotVoidACapturedHold() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    Ledger.post(hold.capture(ACTOR, 100, txId(), payer, merchant, NOW), accounts());

    assertRejected(() -> hold.voidHold(ACTOR, payer, NOW), ErrorCode.HOLD_NOT_ACTIVE);
  }

  @Test
  void expiringReleasesTheFundsOnceTheDeadlinePasses() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    assertThat(hold.isExpiredAt(NOW.plus(ONE_HOUR).minusMillis(1))).isFalse();
    assertThat(hold.isExpiredAt(NOW.plus(ONE_HOUR))).isTrue();

    hold.expire(payer, NOW.plus(ONE_HOUR));

    assertThat(hold.status()).isEqualTo(HoldStatus.EXPIRED);
    assertThat(payer.heldAmount()).isZero();
  }

  @Test
  void cannotExpireBeforeTheDeadlineOrTwice() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);

    assertThatIllegalStateException().isThrownBy(() -> hold.expire(payer, NOW));

    hold.expire(payer, NOW.plus(ONE_HOUR));
    assertThatIllegalStateException().isThrownBy(() -> hold.expire(payer, NOW.plus(ONE_HOUR)));
  }

  @Test
  void operationsRequireTheAccountsTheHoldWasPlacedOn() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    Account stranger = customer("mallory", CurrencyCode.BRL, 100, 0);

    assertThatIllegalArgumentException().isThrownBy(() -> hold.voidHold(ACTOR, stranger, NOW));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> hold.capture(ACTOR, 1, txId(), stranger, merchant, NOW));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> hold.capture(ACTOR, 1, txId(), payer, stranger, NOW));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> hold.expire(stranger, NOW.plus(ONE_HOUR)));
  }

  @Test
  void aHoldRemembersWhoAuthorizedItAndWhoCapturedIt() {
    Actor authorizer = new Actor("operator-1");
    Actor capturer = new Actor("operator-2");
    Hold hold = Hold.authorize(holdId(), authorizer, payer, merchant, brl(4_000), ONE_HOUR, NOW);

    assertThat(hold.authorizedBy()).isEqualTo(authorizer);
    assertThat(hold.closedBy()).isNull();

    var tx = hold.capture(capturer, 1_000, txId(), payer, merchant, NOW.plusSeconds(1));

    assertThat(hold.authorizedBy()).isEqualTo(authorizer);
    assertThat(hold.closedBy()).isEqualTo(capturer);
    assertThat(tx.initiatedBy()).isEqualTo(capturer);
  }

  @Test
  void aVoidRecordsWhoVoidedItAndAnExpiryRecordsTheSystem() {
    Actor voider = new Actor("operator-3");
    Hold voided = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(1_000), ONE_HOUR, NOW);
    Hold expiring = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(1_000), ONE_HOUR, NOW);

    voided.voidHold(voider, payer, NOW.plusSeconds(1));
    expiring.expire(payer, NOW.plus(ONE_HOUR));

    assertThat(voided.closedBy()).isEqualTo(voider);
    assertThat(expiring.closedBy()).isEqualTo(Actor.SYSTEM);
  }

  @Test
  void transitionsNeedAnActorAndLeaveTheFundsUntouchedWithoutOne() {
    assertThatNullPointerException()
        .isThrownBy(() -> Hold.authorize(holdId(), null, payer, merchant, brl(1), ONE_HOUR, NOW));
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(100), ONE_HOUR, NOW);
    assertThatNullPointerException().isThrownBy(() -> hold.voidHold(null, payer, NOW));
    assertThatNullPointerException()
        .isThrownBy(() -> hold.capture(null, 100, txId(), payer, merchant, NOW));

    assertThat(payer.heldAmount()).isEqualTo(100);
    assertThat(hold.status()).isEqualTo(HoldStatus.ACTIVE);
  }

  @Test
  void onlyClosedHoldsRecordWhoClosedThem() {
    assertThatIllegalArgumentException().isThrownBy(() -> restored(HoldStatus.ACTIVE, ACTOR));
    assertThatIllegalArgumentException().isThrownBy(() -> restored(HoldStatus.VOIDED, null));

    assertThat(restored(HoldStatus.VOIDED, ACTOR).closedBy()).isEqualTo(ACTOR);
    assertThat(restored(HoldStatus.ACTIVE, null).closedBy()).isNull();
  }

  private Hold restored(HoldStatus status, Actor closedBy) {
    return Hold.restore(
        holdId(),
        payer.id(),
        merchant.id(),
        CurrencyCode.BRL,
        100,
        status,
        NOW.plus(ONE_HOUR),
        null,
        null,
        ACTOR,
        closedBy,
        NOW,
        NOW);
  }

  private Map<AccountId, Account> accounts() {
    return Map.of(payer.id(), payer, merchant.id(), merchant);
  }

  private static HoldId holdId() {
    return new HoldId(UUID.randomUUID());
  }

  @Test
  void aSingleCentCanBeCaptured() {
    Hold hold = Hold.authorize(holdId(), ACTOR, payer, merchant, brl(4_000), ONE_HOUR, NOW);

    var tx = hold.capture(ACTOR, 1, txId(), payer, merchant, NOW.plusSeconds(1));

    assertThat(hold.capturedAmount()).isEqualTo(1);
    assertThat(tx.postings())
        .containsExactly(new Posting(payer.id(), -1), new Posting(merchant.id(), 1));
  }
}
