package dev.guillen.ledger.application;

import java.util.Objects;

/** The authenticated principal behind a request. Operators may act on any account. */
public record Caller(String subject, boolean operator) {

  public Caller {
    Objects.requireNonNull(subject, "subject");
  }
}
