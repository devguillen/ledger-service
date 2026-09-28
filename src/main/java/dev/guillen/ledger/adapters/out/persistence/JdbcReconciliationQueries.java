package dev.guillen.ledger.adapters.out.persistence;

import dev.guillen.ledger.application.port.ReconciliationQueries;
import dev.guillen.ledger.application.reconciliation.Mismatch;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Full-scan checks, fine at portfolio scale. At production scale these would run incrementally (per
 * partition of accounts, or against postings since the last checkpoint) on a replica.
 */
@Repository
class JdbcReconciliationQueries implements ReconciliationQueries {

  private final JdbcClient jdbc;

  JdbcReconciliationQueries(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public List<Mismatch> balanceVersusPostings() {
    return jdbc.sql(
            """
            SELECT a.id::text AS subject,
                   'balance=' || a.balance || ' postings=' || COALESCE(p.total, 0) AS detail
            FROM accounts a
            LEFT JOIN (SELECT account_id, SUM(amount) AS total FROM postings GROUP BY account_id) p
              ON p.account_id = a.id
            WHERE a.balance <> COALESCE(p.total, 0)
            """)
        .query(
            (rs, row) ->
                mismatch(Mismatch.BALANCE_EQUALS_POSTINGS, rs.getString(1), rs.getString(2)))
        .list();
  }

  @Override
  public List<Mismatch> currencyTotals() {
    return jdbc.sql(
            """
            SELECT currency, 'sum=' || SUM(balance)
            FROM accounts GROUP BY currency HAVING SUM(balance) <> 0
            """)
        .query(
            (rs, row) ->
                mismatch(Mismatch.CURRENCY_TOTAL_IS_ZERO, rs.getString(1), rs.getString(2)))
        .list();
  }

  @Override
  public List<Mismatch> negativeCustomerFunds() {
    return jdbc.sql(
            """
            SELECT id::text, 'balance=' || balance || ' held=' || held_amount
            FROM accounts
            WHERE type = 'CUSTOMER' AND (balance < 0 OR balance - held_amount < 0)
            """)
        .query(
            (rs, row) ->
                mismatch(Mismatch.CUSTOMER_FUNDS_NON_NEGATIVE, rs.getString(1), rs.getString(2)))
        .list();
  }

  @Override
  public List<Mismatch> heldVersusActiveHolds() {
    return jdbc.sql(
            """
            SELECT a.id::text, 'held=' || a.held_amount || ' activeHolds=' || COALESCE(h.total, 0)
            FROM accounts a
            LEFT JOIN (SELECT account_id, SUM(amount) AS total FROM holds
                       WHERE status = 'ACTIVE' GROUP BY account_id) h
              ON h.account_id = a.id
            WHERE a.held_amount <> COALESCE(h.total, 0)
            """)
        .query(
            (rs, row) ->
                mismatch(Mismatch.HELD_EQUALS_ACTIVE_HOLDS, rs.getString(1), rs.getString(2)))
        .list();
  }

  private static Mismatch mismatch(String invariant, String subject, String detail) {
    return new Mismatch(invariant, subject, detail);
  }
}
