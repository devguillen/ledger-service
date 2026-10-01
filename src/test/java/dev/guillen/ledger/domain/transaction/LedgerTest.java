package dev.guillen.ledger.domain.transaction;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static dev.guillen.ledger.domain.Fixtures.ACTOR;
import static dev.guillen.ledger.domain.Fixtures.NOW;
import static dev.guillen.ledger.domain.Fixtures.brl;
import static dev.guillen.ledger.domain.Fixtures.customer;
import static dev.guillen.ledger.domain.Fixtures.settlement;
import static dev.guillen.ledger.domain.Fixtures.txId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LedgerTest {

  @Test
  void postingAppliesEveryPostingAndReportsRunningBalances() {
    Account alice = customer(CurrencyCode.BRL, 1_000);
    Account bob = customer("bob", CurrencyCode.BRL, 50, 0);
    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(300), null, NOW);

    List<Entry> entries = Ledger.post(tx, byId(alice, bob));

    assertThat(entries)
        .containsExactly(new Entry(alice.id(), -300, 700), new Entry(bob.id(), 300, 350));
    assertThat(alice.balance()).isEqualTo(700);
    assertThat(bob.balance()).isEqualTo(350);
  }

  @Test
  void overdraftIsRejected() {
    Account alice = customer(CurrencyCode.BRL, 100);
    Account bob = customer("bob", CurrencyCode.BRL, 0, 0);
    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(150), null, NOW);

    assertRejected(() -> Ledger.post(tx, byId(alice, bob)), ErrorCode.INSUFFICIENT_FUNDS);
  }

  @Test
  void aRejectedTransactionLeavesEveryAccountUntouched() {
    // The credit comes first, so a one-pass implementation would credit bob before failing on
    // alice.
    Account alice = customer(CurrencyCode.BRL, 100);
    Account bob = customer("bob", CurrencyCode.BRL, 0, 0);
    var tx =
        new LedgerTransaction(
            txId(),
            TransactionType.TRANSFER,
            CurrencyCode.BRL,
            List.of(new Posting(bob.id(), 150), new Posting(alice.id(), -150)),
            null,
            null,
            ACTOR,
            NOW);

    assertRejected(() -> Ledger.post(tx, byId(alice, bob)), ErrorCode.INSUFFICIENT_FUNDS);
    assertThat(bob.balance()).isZero();
    assertThat(alice.balance()).isEqualTo(100);
  }

  @Test
  void heldFundsCannotBeSpent() {
    Account alice = customer("alice", CurrencyCode.BRL, 100, 60);
    Account bob = customer("bob", CurrencyCode.BRL, 0, 0);
    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(50), null, NOW);

    assertRejected(() -> Ledger.post(tx, byId(alice, bob)), ErrorCode.INSUFFICIENT_FUNDS);
  }

  @Test
  void settlementAccountGoesNegativeOnDeposit() {
    Account settlement = settlement(CurrencyCode.BRL);
    Account alice = customer(CurrencyCode.BRL, 0);
    var tx = LedgerTransaction.deposit(txId(), ACTOR, settlement, alice, brl(500), null, NOW);

    Ledger.post(tx, byId(settlement, alice));

    assertThat(settlement.balance()).isEqualTo(-500);
    assertThat(alice.balance()).isEqualTo(500);
  }

  @Test
  void everyPostedAccountMustBeProvided() {
    Account alice = customer(CurrencyCode.BRL, 1_000);
    Account bob = customer("bob", CurrencyCode.BRL, 0, 0);
    var tx = LedgerTransaction.transfer(txId(), ACTOR, alice, bob, brl(1), null, NOW);

    assertThatIllegalStateException().isThrownBy(() -> Ledger.post(tx, byId(alice)));
  }

  @Test
  void accountCurrencyMustMatchTheTransaction() {
    Account alice = customer(CurrencyCode.BRL, 1_000);
    Account dollars = customer("bob", CurrencyCode.USD, 0, 0);
    var tx =
        new LedgerTransaction(
            txId(),
            TransactionType.TRANSFER,
            CurrencyCode.BRL,
            List.of(new Posting(alice.id(), -1), new Posting(dollars.id(), 1)),
            null,
            null,
            ACTOR,
            NOW);

    assertRejected(() -> Ledger.post(tx, byId(alice, dollars)), ErrorCode.CURRENCY_MISMATCH);
    assertThat(alice.balance()).isEqualTo(1_000);
  }

  @Test
  void overflowAbortsBeforeAnyAccountChanges() {
    Account settlement = settlement(CurrencyCode.BRL);
    Account rich = customer(CurrencyCode.BRL, Long.MAX_VALUE - 10);
    var tx = LedgerTransaction.deposit(txId(), ACTOR, settlement, rich, brl(100), null, NOW);

    assertThatExceptionOfType(ArithmeticException.class)
        .isThrownBy(() -> Ledger.post(tx, byId(settlement, rich)));
    assertThat(settlement.balance()).isZero();
  }

  private static Map<AccountId, Account> byId(Account... accounts) {
    var map = new java.util.HashMap<AccountId, Account>();
    for (Account account : accounts) {
      map.put(account.id(), account);
    }
    return map;
  }
}
