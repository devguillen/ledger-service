package dev.guillen.ledger.adapters.in.web;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.domain.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StatementCursorTest {

  @Test
  void encodesAnOpaqueUrlSafeToken() {
    // base64url("v1:12345") without padding
    assertThat(StatementCursor.encode(12_345)).isEqualTo("djE6MTIzNDU");
  }

  @Test
  void decodesWhatItEncoded() {
    assertThat(StatementCursor.decode("djE6MTIzNDU")).isEqualTo(12_345);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not base64 !", "djI6NQ", "djE6eA", "djE6LTM", "djE6MA"})
  void rejectsTokensItDidNotIssue(String token) {
    // djI6NQ = "v2:5", djE6eA = "v1:x", djE6LTM = "v1:-3", djE6MA = "v1:0"
    assertRejected(() -> StatementCursor.decode(token), ErrorCode.VALIDATION_FAILED);
  }
}
