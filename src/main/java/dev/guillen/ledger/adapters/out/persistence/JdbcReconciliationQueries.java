package dev.guillen.ledger.adapters.out.persistence;

import dev.guillen.ledger.application.port.ReconciliationQueries;
import dev.guillen.ledger.application.reconciliation.Mismatch;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Full-scan checks, fine at portfolio scale. At production scale these would run incrementally (per
 * partition of accounts, or against postings since the last checkpoint) on a replica.
 *
 * <p>Each check runs in a read-only transaction under the reconciliation's own statement timeout
 * ({@code ledger.jobs.reconciliation-timeout}). The request path's 30 s would cancel the scans on a
 * large ledger, and every run would then fail.
 */
@Repository
class JdbcReconciliationQueries implements ReconciliationQueries {

  private final JdbcClient jdbc;
  private final TransactionTemplate readOnly;
  private final Duration timeout;

  JdbcReconciliationQueries(
      JdbcClient jdbc,
      PlatformTransactionManager transactions,
      @Value("${ledger.jobs.reconciliation-timeout:10m}") Duration timeout) {
    this.jdbc = jdbc;
    this.readOnly = new TransactionTemplate(transactions);
    this.readOnly.setReadOnly(true);
    this.timeout = timeout;
  }

  /** Runs one check under the reconciliation timeout; the setting ends with the transaction. */
  <T> T inCheck(Function<JdbcClient, T> check) {
    return readOnly.execute(
        status -> {
          jdbc.sql("SELECT set_config('statement_timeout', :millis, true)")
              .param("millis", String.valueOf(timeout.toMillis()))
              .query(String.class)
              .single();
          return check.apply(jdbc);
        });
  }

  @Override
  public List<Mismatch> balanceVersusPostings() {
    return inCheck(
        sql ->
            sql.sql(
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
                        mismatch(
                            Mismatch.BALANCE_EQUALS_POSTINGS, rs.getString(1), rs.getString(2)))
                .list());
  }

  @Override
  public List<Mismatch> currencyTotals() {
    return inCheck(
        sql ->
            sql.sql(
                    """
            SELECT currency, 'sum=' || SUM(balance)
            FROM accounts GROUP BY currency HAVING SUM(balance) <> 0
            """)
                .query(
                    (rs, row) ->
                        mismatch(Mismatch.CURRENCY_TOTAL_IS_ZERO, rs.getString(1), rs.getString(2)))
                .list());
  }

  @Override
  public List<Mismatch> negativeCustomerFunds() {
    return inCheck(
        sql ->
            sql.sql(
                    """
            SELECT id::text, 'balance=' || balance || ' held=' || held_amount
            FROM accounts
            WHERE type = 'CUSTOMER' AND (balance < 0 OR balance - held_amount < 0)
            """)
                .query(
                    (rs, row) ->
                        mismatch(
                            Mismatch.CUSTOMER_FUNDS_NON_NEGATIVE, rs.getString(1), rs.getString(2)))
                .list());
  }

  @Override
  public List<Mismatch> heldVersusActiveHolds() {
    return inCheck(
        sql ->
            sql.sql(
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
                        mismatch(
                            Mismatch.HELD_EQUALS_ACTIVE_HOLDS, rs.getString(1), rs.getString(2)))
                .list());
  }

  private static Mismatch mismatch(String invariant, String subject, String detail) {
    return new Mismatch(invariant, subject, detail);
  }
}
