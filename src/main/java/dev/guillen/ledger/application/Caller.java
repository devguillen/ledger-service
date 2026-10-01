package dev.guillen.ledger.application;

import dev.guillen.ledger.domain.Actor;
import java.util.Objects;

/** The authenticated principal behind a request. Operators may act on any account. */
public record Caller(String subject, boolean operator) {

  public Caller {
    Objects.requireNonNull(subject, "subject");
  }

  /** The caller as recorded in the audit trail. */
  public Actor actor() {
    return new Actor(subject);
  }
}
