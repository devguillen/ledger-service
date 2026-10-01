package dev.guillen.ledger.adapters.in.web;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.account.AccountId;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PageCursorsTest {

  private final AccountId account =
      new AccountId(UUID.fromString("0192c0de-0000-7000-8000-000000000001"));

  @Test
  void statementCursorsAreOpaqueUrlSafeTokens() {
    // base64url("v1:12345") without padding
    assertThat(PageCursors.statement(12_345)).isEqualTo("djE6MTIzNDU");
    assertThat(PageCursors.statementBeforeSeq("djE6MTIzNDU")).isEqualTo(12_345);
  }

  @Test
  void accountCursorsRoundTrip() {
    String cursor = PageCursors.accounts(account);

    assertThat(cursor).doesNotContain(account.toString()).matches("[A-Za-z0-9_-]+");
    assertThat(PageCursors.accountsAfter(cursor)).isEqualTo(account);
  }

  @Test
  void aCursorFromOneListingIsRejectedByAnother() {
    String statement = PageCursors.statement(5);
    String accounts = PageCursors.accounts(account);

    assertRejected(() -> PageCursors.accountsAfter(statement), ErrorCode.VALIDATION_FAILED);
    assertRejected(() -> PageCursors.statementBeforeSeq(accounts), ErrorCode.VALIDATION_FAILED);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not base64 !", "djI6NQ", "djE6eA", "djE6LTM", "djE6MA"})
  void rejectsStatementCursorsItDidNotIssue(String token) {
    // djI6NQ = "v2:5", djE6eA = "v1:x", djE6LTM = "v1:-3", djE6MA = "v1:0"
    assertRejected(() -> PageCursors.statementBeforeSeq(token), ErrorCode.VALIDATION_FAILED);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not base64 !", "YWNjb3VudHMudjE6eA", "YWNjb3VudHMudjI6"})
  void rejectsAccountCursorsItDidNotIssue(String token) {
    // YWNjb3VudHMudjE6eA = "accounts.v1:x", YWNjb3VudHMudjI6 = "accounts.v2:"
    assertRejected(() -> PageCursors.accountsAfter(token), ErrorCode.VALIDATION_FAILED);
  }
}
