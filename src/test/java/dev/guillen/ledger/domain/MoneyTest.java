package dev.guillen.ledger.domain;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {

  @Test
  void acceptsTheSmallestAndLargestAllowedAmounts() {
    assertThat(new Money(1, CurrencyCode.BRL).amount()).isEqualTo(1);
    assertThat(new Money(1_000_000_000_000L, CurrencyCode.BRL).amount())
        .isEqualTo(1_000_000_000_000L);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1, Long.MIN_VALUE, 1_000_000_000_001L})
  void rejectsAmountsOutsideTheAllowedRange(long amount) {
    assertRejected(() -> new Money(amount, CurrencyCode.BRL), ErrorCode.VALIDATION_FAILED);
  }

  @Test
  void requiresACurrency() {
    assertThatNullPointerException().isThrownBy(() -> new Money(10, null));
  }
}
