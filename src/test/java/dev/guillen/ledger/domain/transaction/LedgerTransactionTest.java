package dev.guillen.ledger.domain.transaction;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static dev.guillen.ledger.domain.Fixtures.ACTOR;
import static dev.guillen.ledger.domain.Fixtures.NOW;
import static dev.guillen.ledger.domain.Fixtures.brl;
import static dev.guillen.ledger.domain.Fixtures.customer;
import static dev.guillen.ledger.domain.Fixtures.settlement;
import static dev.guillen.ledger.domain.Fixtures.txId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.hold.HoldId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LedgerTransactionTest {

  private final Account alice = customer(CurrencyCode.BRL, 1_000);
  private final Account bob = customer("bob", CurrencyCode.BRL, 0, 0);
  private final Account settlementBrl = settlement(CurrencyCode.BRL);

  @Test
  void depositDebitsSettlementAndCreditsTheCustomer() {
    var id = txId();

    var tx = LedgerTransaction.deposit(id, ACTOR, settlementBrl, alice, brl(250), "payroll", NOW);

    assertThat(tx.id()).isEqualTo(id);
    assertThat(tx.type()).isEqualTo(TransactionType.DEPOSIT);
    assertThat(tx.currency()).isEqualTo(CurrencyCode.BRL);
    assertThat(tx.description()).isEqualTo("payroll");
    assertThat(tx.createdAt()).isEqualTo(NOW);
    assertThat(tx.reverses()).isNull();
    assertThat(tx.postings())
        .containsExactly(new Posting(settlementBrl.id(), -250), new Posting(alice.id(), 250));
  }

  @Test
  void depositTargetMustBeACustomerAccount() {
    assertRejected(
        () ->
            LedgerTransaction.deposit(
                txId(), ACTOR, settlementBrl, settlementBrl, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void depositSourceMustBeTheSystemSettlementAccount() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> LedgerTransaction.deposit(txId(), ACTOR, bob, alice, brl(1), null, NOW));
  }

  @Test
  void depositCurrencyMustMatchTheAccount() {
    Account dollars = customer(CurrencyCode.USD, 0);

    assertRejected(
        () ->
            LedgerTransaction.deposit(
                txId(), ACTOR, settlement(CurrencyCode.USD), dollars, brl(1), null, NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }

  @Test
  void withdrawalDebitsTheCustomerAndCreditsSettlement() {
    var tx = LedgerTransaction.withdrawal(txId(), ACTOR, alice, settlementBrl, brl(400), null, NOW);

    assertThat(tx.type()).isEqualTo(TransactionType.WITHDRAWAL);
    assertThat(tx.postings())
        .containsExactly(new Posting(alice.id(), -400), new Posting(settlementBrl.id(), 400));
  }

  @Test
  void withdrawalSourceMustBeACustomerAccount() {
    assertRejected(
        () ->
            LedgerTransaction.withdrawal(
                txId(), ACTOR, settlementBrl, settlementBrl, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void transferMovesMoneyBetweenCustomers() {
    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(300), "rent", NOW);

    assertThat(tx.type()).isEqualTo(TransactionType.TRANSFER);
    assertThat(tx.postings())
        .containsExactly(new Posting(alice.id(), -300), new Posting(bob.id(), 300));
  }

  @Test
  void transferToSelfIsRejected() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, alice, brl(1), null, NOW),
        ErrorCode.SAME_ACCOUNT);
  }

  @Test
  void transferToASystemAccountIsRejected() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, settlementBrl, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void transferAcrossCurrenciesIsRejected() {
    Account dollars = customer(CurrencyCode.USD, 0);

    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, dollars, brl(1), null, NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }

  @Test
  void descriptionLongerThan500CharactersIsRejected() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), "x".repeat(501), NOW),
        ErrorCode.VALIDATION_FAILED);
  }

  /**
   * A character is a Unicode code point, as for the database column and the API contract: an emoji
   * is one character even though Java stores it as two UTF-16 units.
   */
  @Test
  void descriptionLengthCountsCharactersNotUtf16Units() {
    String emoji = "💸";

    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), emoji.repeat(500), NOW);

    assertThat(tx.description().codePointCount(0, tx.description().length())).isEqualTo(500);
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), emoji.repeat(501), NOW),
        ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void descriptionsCannotContainControlCharacters() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), "rent\u0000", NOW),
        ErrorCode.VALIDATION_FAILED);
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), "line\nbreak", NOW),
        ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void descriptionsMustBeWellFormedUnicode() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), "rent \uD800", NOW),
        ErrorCode.VALIDATION_FAILED);

    // A proper surrogate pair (an emoji) is fine.
    assertThat(
            LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), "rent 💸", NOW)
                .description())
        .isEqualTo("rent 💸");
  }

  @Test
  void postingsMustBalanceToZero() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> newTx(List.of(new Posting(alice.id(), -100), new Posting(bob.id(), 99))));
  }

  @Test
  void aTransactionNeedsAtLeastTwoPostings() {
    assertThatIllegalArgumentException().isThrownBy(() -> newTx(List.of()));
  }

  @Test
  void anAccountAppearsAtMostOncePerTransaction() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                newTx(
                    List.of(
                        new Posting(alice.id(), -100),
                        new Posting(alice.id(), 50),
                        new Posting(bob.id(), 50))));
  }

  @Test
  void postingAmountsAreNeverZero() {
    assertThatIllegalArgumentException().isThrownBy(() -> new Posting(alice.id(), 0));
  }

  @Test
  void reversalNegatesEveryPostingAndPointsAtTheOriginal() {
    var original = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(300), "rent", NOW);
    var reversalId = txId();

    var reversal = original.reverse(reversalId, ACTOR, "duplicate charge", NOW.plusSeconds(60));

    assertThat(reversal.id()).isEqualTo(reversalId);
    assertThat(reversal.type()).isEqualTo(TransactionType.REVERSAL);
    assertThat(reversal.reverses()).isEqualTo(original.id());
    assertThat(reversal.description()).isEqualTo("duplicate charge");
    assertThat(reversal.currency()).isEqualTo(CurrencyCode.BRL);
    assertThat(reversal.postings())
        .containsExactly(new Posting(alice.id(), 300), new Posting(bob.id(), -300));
  }

  @Test
  void aReversalCannotBeReversed() {
    var reversal =
        LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(300), null, NOW)
            .reverse(txId(), ACTOR, "r", NOW);

    assertRejected(
        () -> reversal.reverse(txId(), ACTOR, "again", NOW), ErrorCode.REVERSAL_NOT_ALLOWED);
  }

  @Test
  void onlyReversalsReferenceAnotherTransaction() {
    var postings = List.of(new Posting(alice.id(), -1), new Posting(bob.id(), 1));

    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new LedgerTransaction(
                    txId(),
                    TransactionType.REVERSAL,
                    CurrencyCode.BRL,
                    postings,
                    null,
                    null,
                    ACTOR,
                    NOW));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new LedgerTransaction(
                    txId(),
                    TransactionType.TRANSFER,
                    CurrencyCode.BRL,
                    postings,
                    null,
                    txId(),
                    ACTOR,
                    NOW));
  }

  @Test
  void everyTransactionRecordsWhoInitiatedIt() {
    Actor operator = new Actor("operator-1");
    Actor customer = new Actor("alice");

    assertThat(
            LedgerTransaction.deposit(txId(), operator, settlementBrl, alice, brl(1), null, NOW)
                .initiatedBy())
        .isEqualTo(operator);
    assertThat(
            LedgerTransaction.withdrawal(txId(), customer, alice, settlementBrl, brl(1), null, NOW)
                .initiatedBy())
        .isEqualTo(customer);
    var transfer = LedgerTransaction.transfer(txId(), customer, alice, bob, brl(1), null, NOW);
    assertThat(transfer.initiatedBy()).isEqualTo(customer);
    // A reversal belongs to whoever reversed, not to whoever made the original.
    assertThat(transfer.reverse(txId(), operator, "dup", NOW).initiatedBy()).isEqualTo(operator);
  }

  @Test
  void aTransactionWithoutAnInitiatorIsRejected() {
    assertThatNullPointerException()
        .isThrownBy(() -> LedgerTransaction.transfer(txId(), null, alice, bob, brl(1), null, NOW));
  }

  @Test
  void exposesTheAccountsItTouches() {
    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), null, NOW);

    assertThat(tx.accountIds()).containsExactlyInAnyOrder(alice.id(), bob.id());
  }

  private LedgerTransaction newTx(List<Posting> postings) {
    return new LedgerTransaction(
        txId(), TransactionType.TRANSFER, CurrencyCode.BRL, postings, null, null, ACTOR, NOW);
  }

  @Test
  void theSettlementAccountCannotSendATransfer() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), ACTOR, settlementBrl, bob, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void aWithdrawalPaysOutOnlyToTheSettlementAccount() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> LedgerTransaction.withdrawal(txId(), ACTOR, alice, bob, brl(1), null, NOW));
  }

  @Test
  void withdrawalCurrencyMustMatchTheAccount() {
    var dollars = customer("dave", CurrencyCode.USD, 100, 0);

    assertRejected(
        () ->
            LedgerTransaction.withdrawal(txId(), ACTOR, dollars, settlementBrl, brl(1), null, NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }

  @Test
  void aCaptureCannotMoveMoneyBetweenCurrencies() {
    var dollars = customer("dave", CurrencyCode.USD, 0, 0);

    assertRejected(
        () ->
            LedgerTransaction.holdCapture(
                txId(), ACTOR, alice, dollars, brl(1), new HoldId(UUID.randomUUID()), NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }
}
