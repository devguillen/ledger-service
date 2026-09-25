package dev.guillen.ledger.domain;

import java.util.Objects;

/** A business rule rejected the request. Carries a stable {@link ErrorCode} for clients. */
public final class LedgerException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ErrorCode code;

  public LedgerException(ErrorCode code, String message) {
    super(message);
    this.code = Objects.requireNonNull(code, "code");
  }

  public ErrorCode code() {
    return code;
  }
}
