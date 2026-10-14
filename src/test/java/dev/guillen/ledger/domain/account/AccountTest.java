package dev.guillen.ledger.domain.account;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static dev.guillen.ledger.domain.Fixtures.NOW;
import static dev.guillen.ledger.domain.Fixtures.customer;
import static dev.guillen.ledger.domain.Fixtures.settlement;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AccountTest {

  @Test
  void openCustomerStartsEmptyAndOwnedByTheCaller() {
    var id = new AccountId(UUID.randomUUID());

    Account account = Account.openCustomer(id, "alice", CurrencyCode.USD, NOW);

    assertThat(account.id()).isEqualTo(id);
    assertThat(account.type()).isEqualTo(AccountType.CUSTOMER);
    assertThat(account.currency()).isEqualTo(CurrencyCode.USD);
    assertThat(account.balance()).isZero();
    assertThat(account.heldAmount()).isZero();
    assertThat(account.createdAt()).isEqualTo(NOW);
    assertThat(account.isOwnedBy("alice")).isTrue();
    assertThat(account.isOwnedBy("bob")).isFalse();
  }

  @Test
  void placingAHoldReducesAvailableButNotLedgerBalance() {
    Account account = customer(CurrencyCode.BRL, 100);

    account.placeHold(60);

    assertThat(account.balance()).isEqualTo(100);
    assertThat(account.heldAmount()).isEqualTo(60);
    assertThat(account.availableBalance()).isEqualTo(40);
  }

  @Test
  void cannotHoldMoreThanIsAvailable() {
    Account account = customer("alice", CurrencyCode.BRL, 100, 60);

    assertRejected(() -> account.placeHold(41), ErrorCode.INSUFFICIENT_FUNDS);
    assertThat(account.heldAmount()).isEqualTo(60);
  }

  @Test
  void holdAmountsMustBePositive() {
    Account account = customer(CurrencyCode.BRL, 100);

    assertThatIllegalArgumentException().isThrownBy(() -> account.placeHold(0));
    assertThatIllegalArgumentException().isThrownBy(() -> account.releaseHold(0));
  }

  @Test
  void releasingAHoldRestoresAvailableBalance() {
    Account account = customer("alice", CurrencyCode.BRL, 100, 60);

    account.releaseHold(60);

    assertThat(account.availableBalance()).isEqualTo(100);
  }

  @Test
  void cannotReleaseMoreThanIsHeld() {
    Account account = customer("alice", CurrencyCode.BRL, 100, 60);

    assertThatIllegalStateException().isThrownBy(() -> account.releaseHold(61));
  }

  @Test
  void customerCannotBeDebitedBelowAvailableBalance() {
    Account account = customer("alice", CurrencyCode.BRL, 100, 30);

    assertRejected(() -> account.applyPosting(-71), ErrorCode.INSUFFICIENT_FUNDS);
    assertThat(account.balance()).isEqualTo(100);

    account.applyPosting(-70);
    assertThat(account.balance()).isEqualTo(30);
    assertThat(account.availableBalance()).isZero();
  }

  @Test
  void systemAccountMayGoNegative() {
    Account account = settlement(CurrencyCode.BRL);

    account.applyPosting(-500);

    assertThat(account.balance()).isEqualTo(-500);
  }

  @Test
  void balanceOverflowIsAnErrorNotAWrapAround() {
    Account account = customer(CurrencyCode.BRL, Long.MAX_VALUE - 10);

    org.assertj.core.api.Assertions.assertThatExceptionOfType(ArithmeticException.class)
        .isThrownBy(() -> account.applyPosting(100));
    assertThat(account.balance()).isEqualTo(Long.MAX_VALUE - 10);
  }

  @Test
  void aDebitMayUseExactlyTheAvailableFunds() {
    Account account = customer("alice", CurrencyCode.BRL, 100, 30);

    account.applyPosting(-70);

    assertThat(account.balance()).isEqualTo(30);
    assertThat(account.availableBalance()).isZero();
  }

  @Test
  void anOverdraftNamesTheDebitAsAPositiveAmount() {
    Account account = customer(CurrencyCode.BRL, 100);

    assertThatThrownBy(() -> account.applyPosting(-101))
        .hasMessageEndingWith("insufficient available funds for a debit of 101");
  }

  @Test
  void aHoldMayReserveExactlyTheAvailableFunds() {
    Account account = customer("alice", CurrencyCode.BRL, 100, 40);

    account.placeHold(60);

    assertThat(account.availableBalance()).isZero();
  }

  @Test
  void aCustomerAccountKnowsItsOwner() {
    Account account =
        Account.openCustomer(new AccountId(UUID.randomUUID()), "alice", CurrencyCode.BRL, NOW);

    assertThat(account.ownerId()).isEqualTo("alice");
  }
}
