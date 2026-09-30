package dev.guillen.ledger.domain.transaction;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static dev.guillen.ledger.domain.Fixtures.NOW;
import static dev.guillen.ledger.domain.Fixtures.brl;
import static dev.guillen.ledger.domain.Fixtures.customer;
import static dev.guillen.ledger.domain.Fixtures.settlement;
import static dev.guillen.ledger.domain.Fixtures.txId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.account.Account;
import java.util.List;
import org.junit.jupiter.api.Test;

class LedgerTransactionTest {

  private final Account alice = customer(CurrencyCode.BRL, 1_000);
  private final Account bob = customer("bob", CurrencyCode.BRL, 0, 0);
  private final Account settlementBrl = settlement(CurrencyCode.BRL);

  @Test
  void depositDebitsSettlementAndCreditsTheCustomer() {
    var id = txId();

    var tx = LedgerTransaction.deposit(id, settlementBrl, alice, brl(250), "payroll", NOW);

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
        () -> LedgerTransaction.deposit(txId(), settlementBrl, settlementBrl, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void depositSourceMustBeTheSystemSettlementAccount() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> LedgerTransaction.deposit(txId(), bob, alice, brl(1), null, NOW));
  }

  @Test
  void depositCurrencyMustMatchTheAccount() {
    Account dollars = customer(CurrencyCode.USD, 0);

    assertRejected(
        () ->
            LedgerTransaction.deposit(
                txId(), settlement(CurrencyCode.USD), dollars, brl(1), null, NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }

  @Test
  void withdrawalDebitsTheCustomerAndCreditsSettlement() {
    var tx = LedgerTransaction.withdrawal(txId(), alice, settlementBrl, brl(400), null, NOW);

    assertThat(tx.type()).isEqualTo(TransactionType.WITHDRAWAL);
    assertThat(tx.postings())
        .containsExactly(new Posting(alice.id(), -400), new Posting(settlementBrl.id(), 400));
  }

  @Test
  void withdrawalSourceMustBeACustomerAccount() {
    assertRejected(
        () -> LedgerTransaction.withdrawal(txId(), settlementBrl, settlementBrl, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void transferMovesMoneyBetweenCustomers() {
    var tx = LedgerTransaction.transfer(txId(), alice, bob, brl(300), "rent", NOW);

    assertThat(tx.type()).isEqualTo(TransactionType.TRANSFER);
    assertThat(tx.postings())
        .containsExactly(new Posting(alice.id(), -300), new Posting(bob.id(), 300));
  }

  @Test
  void transferToSelfIsRejected() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, alice, brl(1), null, NOW),
        ErrorCode.SAME_ACCOUNT);
  }

  @Test
  void transferToASystemAccountIsRejected() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, settlementBrl, brl(1), null, NOW),
        ErrorCode.INVALID_ACCOUNT_TYPE);
  }

  @Test
  void transferAcrossCurrenciesIsRejected() {
    Account dollars = customer(CurrencyCode.USD, 0);

    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, dollars, brl(1), null, NOW),
        ErrorCode.CURRENCY_MISMATCH);
  }

  @Test
  void descriptionLongerThan500CharactersIsRejected() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, bob, brl(1), "x".repeat(501), NOW),
        ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void descriptionsCannotContainControlCharacters() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, bob, brl(1), "rent\u0000", NOW),
        ErrorCode.VALIDATION_FAILED);
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, bob, brl(1), "line\nbreak", NOW),
        ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void descriptionsMustBeWellFormedUnicode() {
    assertRejected(
        () -> LedgerTransaction.transfer(txId(), alice, bob, brl(1), "rent \uD800", NOW),
        ErrorCode.VALIDATION_FAILED);

    // A proper surrogate pair (an emoji) is fine.
    assertThat(LedgerTransaction.transfer(txId(), alice, bob, brl(1), "rent 💸", NOW).description())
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
    var original = LedgerTransaction.transfer(txId(), alice, bob, brl(300), "rent", NOW);
    var reversalId = txId();

    var reversal = original.reverse(reversalId, "duplicate charge", NOW.plusSeconds(60));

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
        LedgerTransaction.transfer(txId(), alice, bob, brl(300), null, NOW)
            .reverse(txId(), "r", NOW);

    assertRejected(() -> reversal.reverse(txId(), "again", NOW), ErrorCode.REVERSAL_NOT_ALLOWED);
  }

  @Test
  void onlyReversalsReferenceAnotherTransaction() {
    var postings = List.of(new Posting(alice.id(), -1), new Posting(bob.id(), 1));

    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new LedgerTransaction(
                    txId(), TransactionType.REVERSAL, CurrencyCode.BRL, postings, null, null, NOW));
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
                    NOW));
  }

  @Test
  void exposesTheAccountsItTouches() {
    var tx = LedgerTransaction.transfer(txId(), alice, bob, brl(1), null, NOW);

    assertThat(tx.accountIds()).containsExactlyInAnyOrder(alice.id(), bob.id());
  }

  private LedgerTransaction newTx(List<Posting> postings) {
    return new LedgerTransaction(
        txId(), TransactionType.TRANSFER, CurrencyCode.BRL, postings, null, null, NOW);
  }
}
