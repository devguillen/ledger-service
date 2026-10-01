package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.AccountId;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset-pagination cursors. Each listing has its own versioned prefix, so a cursor issued
 * by one listing is rejected by another, and the format can change without breaking clients.
 */
final class PageCursors {

  private static final String STATEMENT = "v1:";
  private static final String ACCOUNTS = "accounts.v1:";

  private PageCursors() {}

  static String statement(long beforeSeq) {
    return encode(STATEMENT + beforeSeq);
  }

  static long statementBeforeSeq(String cursor) {
    try {
      long seq = Long.parseLong(payload(cursor, STATEMENT));
      if (seq > 0) {
        return seq;
      }
    } catch (NumberFormatException malformed) {
      // Fall through to the uniform rejection below.
    }
    throw invalid();
  }

  static String accounts(AccountId after) {
    return encode(ACCOUNTS + after.value());
  }

  static AccountId accountsAfter(String cursor) {
    String id = payload(cursor, ACCOUNTS);
    try {
      UUID after = UUID.fromString(id);
      // UUID.fromString also accepts non-canonical spellings, which this class never issues.
      if (after.toString().equals(id)) {
        return new AccountId(after);
      }
    } catch (IllegalArgumentException malformed) {
      // Fall through to the uniform rejection below.
    }
    throw invalid();
  }

  private static String encode(String raw) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  /** What follows {@code prefix} in the decoded cursor; anything else is rejected. */
  private static String payload(String cursor, String prefix) {
    String raw;
    try {
      raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException notBase64) {
      throw invalid();
    }
    if (!raw.startsWith(prefix)) {
      throw invalid();
    }
    return raw.substring(prefix.length());
  }

  private static LedgerException invalid() {
    return new LedgerException(ErrorCode.VALIDATION_FAILED, "Invalid pagination cursor");
  }
}
