package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.domain.ErrorCode;
import org.springframework.http.HttpStatus;

/** Maps business error codes to HTTP statuses. */
final class ErrorStatus {

  private ErrorStatus() {}

  static HttpStatus of(ErrorCode code) {
    return switch (code) {
      case VALIDATION_FAILED, IDEMPOTENCY_KEY_MISSING -> HttpStatus.BAD_REQUEST;
      case ACCOUNT_NOT_FOUND, TRANSACTION_NOT_FOUND, HOLD_NOT_FOUND -> HttpStatus.NOT_FOUND;
      case HOLD_NOT_ACTIVE, HOLD_EXPIRED, TRANSACTION_ALREADY_REVERSED -> HttpStatus.CONFLICT;
      case INSUFFICIENT_FUNDS,
          CURRENCY_MISMATCH,
          UNSUPPORTED_CURRENCY,
          SAME_ACCOUNT,
          INVALID_ACCOUNT_TYPE,
          CAPTURE_EXCEEDS_HOLD,
          REVERSAL_NOT_ALLOWED,
          IDEMPOTENCY_KEY_REUSED ->
          HttpStatus.UNPROCESSABLE_CONTENT;
    };
  }
}
