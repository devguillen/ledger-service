package dev.guillen.ledger.adapters.in.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import tools.jackson.databind.json.JsonMapper;

/**
 * Identifies a request by method, path and parsed body, so the same idempotency key cannot be
 * reused for a different operation. Hashing the parsed body ignores whitespace differences.
 */
final class RequestFingerprint {

  private RequestFingerprint() {}

  static String of(String method, String path, Object body, JsonMapper json) {
    String canonical =
        method + " " + path + "\n" + (body == null ? "" : json.writeValueAsString(body));
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by every JVM", e);
    }
  }
}
