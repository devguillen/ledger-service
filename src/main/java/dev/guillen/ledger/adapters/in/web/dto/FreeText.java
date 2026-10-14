package dev.guillen.ledger.adapters.in.web.dto;

/**
 * Rules for client-supplied free text (descriptions, reasons). Checked at the edge so a bad request
 * fails before any lock is taken; the domain enforces the same rule as a backstop.
 */
public final class FreeText {

  /**
   * No control characters (Cc) and no unpaired UTF-16 surrogates (Cs). Anchored, because JSON
   * Schema searches a pattern while Bean Validation matches it against the whole value.
   */
  public static final String PATTERN = "^[^\\p{Cc}\\p{Cs}]*$";

  public static final String MESSAGE = "must not contain control characters or unpaired surrogates";

  /**
   * In characters, that is Unicode code points: what JSON Schema's {@code maxLength} and the
   * database's {@code varchar} count. An emoji is one character, not two UTF-16 units.
   */
  public static final int MAX_LENGTH = 500;

  private FreeText() {}
}
