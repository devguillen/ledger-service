package dev.guillen.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.Fixtures;
import dev.guillen.ledger.domain.account.Account;
import org.junit.jupiter.api.Test;

class AccessPolicyTest {

  private final Account alicesAccount = Fixtures.customer("alice", CurrencyCode.BRL, 0, 0);
  private final Account settlement = Fixtures.settlement(CurrencyCode.BRL);

  @Test
  void customersReachOnlyTheirOwnAccountsAndOperatorsReachAll() {
    assertThat(AccessPolicy.canAccess(new Caller("alice", false), alicesAccount)).isTrue();
    assertThat(AccessPolicy.canAccess(new Caller("bob", false), alicesAccount)).isFalse();
    assertThat(AccessPolicy.canAccess(new Caller("ops", true), alicesAccount)).isTrue();
    assertThat(AccessPolicy.canAccess(new Caller("ops", true), settlement)).isTrue();
  }

  /** Tokens cannot claim "system" (JwtValidation), and this check holds even if one slipped by. */
  @Test
  void aCallerNamedLikeTheSystemOwnerStillCannotReachSystemAccounts() {
    assertThat(settlement.isOwnedBy("system")).isTrue();

    assertThat(AccessPolicy.canAccess(new Caller("system", false), settlement)).isFalse();
  }
}
