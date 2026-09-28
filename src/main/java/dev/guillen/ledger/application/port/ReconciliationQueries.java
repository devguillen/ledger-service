package dev.guillen.ledger.application.port;

import dev.guillen.ledger.application.reconciliation.Mismatch;
import java.util.List;

/**
 * Each check runs as a single statement, so it sees one consistent snapshot even while money is
 * moving.
 */
public interface ReconciliationQueries {

  /** G1: every account's stored balance equals the sum of its postings. */
  List<Mismatch> balanceVersusPostings();

  /** G2: per currency, all balances (customers and settlement) sum to zero. */
  List<Mismatch> currencyTotals();

  /** G3: no customer has a negative balance or negative available funds. */
  List<Mismatch> negativeCustomerFunds();

  /** G4: every account's held amount equals the sum of its active holds. */
  List<Mismatch> heldVersusActiveHolds();
}
