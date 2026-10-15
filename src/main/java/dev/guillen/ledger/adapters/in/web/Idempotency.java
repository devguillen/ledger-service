package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.application.Caller;
import dev.guillen.ledger.application.idempotency.IdempotencyRequest;
import dev.guillen.ledger.application.idempotency.IdempotentResult;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Collections;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** HTTP side of idempotency: the {@code Idempotency-Key} header and the replay marker. */
@Component
class Idempotency {

  static final String KEY_HEADER = "Idempotency-Key";
  static final String REPLAYED_HEADER = "Idempotent-Replayed";
  static final int MAX_KEY_LENGTH = 255;

  private final JsonMapper json;

  Idempotency(JsonMapper json) {
    this.json = json;
  }

  IdempotencyRequest request(Caller caller, String rawKey, HttpServletRequest http, Object body) {
    // Two header lines reach the controller joined with a comma, a key nobody sent. Which of them
    // the client meant is a guess, so neither is used.
    if (Collections.list(http.getHeaders(KEY_HEADER)).size() > 1) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED, "Send exactly one Idempotency-Key header");
    }
    String key = validateKey(rawKey);
    String fingerprint = RequestFingerprint.of(http.getMethod(), http.getRequestURI(), body, json);
    return new IdempotencyRequest(caller.subject(), key, fingerprint);
  }

  static String validateKey(String rawKey) {
    if (rawKey == null || rawKey.isEmpty()) {
      throw new LedgerException(
          ErrorCode.IDEMPOTENCY_KEY_MISSING, "The Idempotency-Key header is required");
    }
    if (rawKey.length() > MAX_KEY_LENGTH || !rawKey.chars().allMatch(c -> c >= 0x21 && c <= 0x7E)) {
      throw new LedgerException(
          ErrorCode.VALIDATION_FAILED,
          "Idempotency-Key must be 1-" + MAX_KEY_LENGTH + " printable ASCII characters");
    }
    return rawKey;
  }

  static <T, R> ResponseEntity<R> created(
      IdempotentResult<T> result, Function<T, URI> location, Function<T, R> body) {
    return builder(HttpStatus.CREATED, result)
        .location(location.apply(result.value()))
        .body(body.apply(result.value()));
  }

  static <T, R> ResponseEntity<R> ok(IdempotentResult<T> result, Function<T, R> body) {
    return builder(HttpStatus.OK, result).body(body.apply(result.value()));
  }

  private static ResponseEntity.BodyBuilder builder(HttpStatus status, IdempotentResult<?> result) {
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
    if (result.replayed()) {
      builder.header(REPLAYED_HEADER, "true");
    }
    return builder;
  }
}
