package dev.guillen.ledger.domain;

import java.util.Objects;

/**
 * Who caused a change: the authenticated subject (customer or operator), or {@link #SYSTEM} for the
 * service's own jobs. Recorded on every transaction and hold transition for the audit trail.
 */
public record Actor(String subject) {

  public static final Actor SYSTEM = new Actor("system");

  /** Rows older than the audit trail, or written by a version that did not record the actor. */
  public static final Actor UNKNOWN = new Actor("unknown");

  private static final int MAX_LENGTH = 255;

  public Actor {
    Objects.requireNonNull(subject, "subject");
    if (subject.isBlank() || subject.length() > MAX_LENGTH) {
      throw new IllegalArgumentException("An actor needs a subject of 1-" + MAX_LENGTH + " chars");
    }
  }

  /** Subjects only the service itself may record, so no caller's token may claim them. */
  public static boolean isReserved(String subject) {
    return SYSTEM.subject.equals(subject) || UNKNOWN.subject.equals(subject);
  }

  @Override
  public String toString() {
    return subject;
  }
}
