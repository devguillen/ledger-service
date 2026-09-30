package dev.guillen.ledger.adapters.in.web.dto;

/**
 * Rules for client-supplied free text (descriptions, reasons). Checked at the edge so a bad request
 * fails before any lock is taken; the domain enforces the same rule as a backstop.
 */
public final class FreeText {

  /** No control characters (Cc) and no unpaired UTF-16 surrogates (Cs). */
  public static final String PATTERN = "[^\\p{Cc}\\p{Cs}]*";

  public static final String MESSAGE = "must not contain control characters or unpaired surrogates";

  private FreeText() {}
}
