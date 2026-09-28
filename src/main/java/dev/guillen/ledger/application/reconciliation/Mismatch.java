package dev.guillen.ledger.application.reconciliation;

/**
 * A violated ledger invariant: {@code invariant} names the rule, {@code subject} the account or
 * currency, {@code detail} the observed values.
 */
public record Mismatch(String invariant, String subject, String detail) {

  public static final String BALANCE_EQUALS_POSTINGS = "BALANCE_EQUALS_POSTINGS";
  public static final String CURRENCY_TOTAL_IS_ZERO = "CURRENCY_TOTAL_IS_ZERO";
  public static final String CUSTOMER_FUNDS_NON_NEGATIVE = "CUSTOMER_FUNDS_NON_NEGATIVE";
  public static final String HELD_EQUALS_ACTIVE_HOLDS = "HELD_EQUALS_ACTIVE_HOLDS";
}
