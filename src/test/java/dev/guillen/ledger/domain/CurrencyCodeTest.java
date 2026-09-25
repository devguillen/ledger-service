package dev.guillen.ledger.domain;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CurrencyCodeTest {

  @Test
  void parsesSupportedCode() {
    assertThat(CurrencyCode.parse("BRL")).isEqualTo(CurrencyCode.BRL);
    assertThat(CurrencyCode.parse("EUR")).isEqualTo(CurrencyCode.EUR);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"brl", "XYZ", "BRLL", " BRL"})
  void rejectsUnsupportedOrMalformedCodes(String raw) {
    assertRejected(() -> CurrencyCode.parse(raw), ErrorCode.UNSUPPORTED_CURRENCY);
  }

  @Test
  void settlementAccountIdsMatchTheSeededRows() {
    // Must stay in sync with V2__seed_settlement_accounts.sql.
    assertThat(CurrencyCode.BRL.settlementAccountId().value())
        .isEqualTo(UUID.fromString("00000000-0000-7000-8000-000000000986"));
    assertThat(CurrencyCode.USD.settlementAccountId().value())
        .isEqualTo(UUID.fromString("00000000-0000-7000-8000-000000000840"));
    assertThat(CurrencyCode.EUR.settlementAccountId().value())
        .isEqualTo(UUID.fromString("00000000-0000-7000-8000-000000000978"));
  }
}
