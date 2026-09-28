package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Opaque keyset-pagination cursor. Versioned so its format can change without breaking clients. */
final class StatementCursor {

  private static final String PREFIX = "v1:";

  private StatementCursor() {}

  static String encode(long seq) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString((PREFIX + seq).getBytes(StandardCharsets.UTF_8));
  }

  static long decode(String token) {
    try {
      String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
      if (raw.startsWith(PREFIX)) {
        long seq = Long.parseLong(raw.substring(PREFIX.length()));
        if (seq > 0) {
          return seq;
        }
      }
    } catch (IllegalArgumentException malformed) {
      // Not base64, or not a number: fall through to the uniform rejection below.
    }
    throw new LedgerException(ErrorCode.VALIDATION_FAILED, "Invalid pagination cursor");
  }
}
