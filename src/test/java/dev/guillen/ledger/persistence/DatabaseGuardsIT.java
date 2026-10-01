package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.support.IntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database is the last line of defence: even buggy application code must not be able to rewrite
 * history, create money, or overdraw a customer.
 *
 * <p>Every committed write here keeps the ledger consistent, because the database is shared with
 * the other integration tests (and the append-only tables cannot be cleaned).
 */
class DatabaseGuardsIT extends IntegrationTest {

  private static final UUID BRL_SETTLEMENT =
      UUID.fromString("00000000-0000-7000-8000-000000000986");

  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate tx;

  @Test
  void settlementAccountsAreSeededForEverySupportedCurrency() {
    List<String> rows =
        jdbc.sql(
                "SELECT id || ':' || currency || ':' || owner_id FROM accounts "
                    + "WHERE type = 'SYSTEM' ORDER BY currency")
            .query(String.class)
            .list();

    assertThat(rows)
        .containsExactly(
            "00000000-0000-7000-8000-000000000986:BRL:system",
            "00000000-0000-7000-8000-000000000978:EUR:system",
            "00000000-0000-7000-8000-000000000840:USD:system");
  }

  @Test
  void postingsCannotBeUpdatedDeletedOrTruncated() {
    UUID txId = committedDeposit(newCustomer("BRL"), 100);

    assertAppendOnly("UPDATE postings SET amount = amount * 2 WHERE transaction_id = ?", txId);
    assertAppendOnly("DELETE FROM postings WHERE transaction_id = ?", txId);
    assertAppendOnly("TRUNCATE postings CASCADE", null);
  }

  @Test
  void transactionsCannotBeUpdatedDeletedOrTruncated() {
    UUID txId = committedDeposit(newCustomer("BRL"), 100);

    assertAppendOnly("UPDATE ledger_transactions SET description = 'rewritten' WHERE id = ?", txId);
    assertAppendOnly("DELETE FROM ledger_transactions WHERE id = ?", txId);
    assertAppendOnly("TRUNCATE ledger_transactions CASCADE", null);
  }

  @Test
  void unbalancedTransactionIsRejectedAtCommit() {
    UUID customer = newCustomer("BRL");
    UUID txId = UUID.randomUUID();

    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    status -> {
                      insertTransaction(txId, "DEPOSIT", "BRL", null);
                      insertPosting(txId, BRL_SETTLEMENT, -100);
                      insertPosting(txId, customer, 99);
                    }))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("unbalanced");
    assertThat(countTransactions(txId)).isZero();
  }

  @Test
  void singlePostingTransactionIsRejectedAtCommit() {
    UUID txId = UUID.randomUUID();

    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    status -> {
                      insertTransaction(txId, "DEPOSIT", "BRL", null);
                      insertPosting(txId, BRL_SETTLEMENT, 100);
                    }))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("unbalanced");
  }

  @Test
  void postingCurrencyMustMatchItsTransaction() {
    UUID dollars = newCustomer("USD");
    UUID txId = UUID.randomUUID();

    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    status -> {
                      insertTransaction(txId, "DEPOSIT", "BRL", null);
                      insertPosting(txId, BRL_SETTLEMENT, -100);
                      insertPosting(txId, dollars, 100);
                    }))
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("currency mismatch");
  }

  @Test
  void customerFundsCannotGoNegative() {
    UUID customer = newCustomer("BRL");

    assertThatThrownBy(() -> setFunds(customer, -1, 0))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("customer_funds_non_negative");
    assertThatThrownBy(() -> setFunds(customer, 0, 1))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("customer_funds_non_negative");
  }

  @Test
  void aTransactionCanBeReversedOnlyOnce() {
    UUID original = committedDeposit(newCustomer("BRL"), 100);

    assertThatThrownBy(
            () ->
                tx.executeWithoutResult(
                    status -> {
                      insertTransaction(UUID.randomUUID(), "REVERSAL", "BRL", original);
                      insertTransaction(UUID.randomUUID(), "REVERSAL", "BRL", original);
                    }))
        .isInstanceOf(DuplicateKeyException.class)
        .hasMessageContaining("ledger_transactions_reversed_once");
  }

  @Test
  void aClosedHoldRecordsWhoClosedItAndAnActiveOneDoesNot() {
    UUID payer = newCustomer("BRL");
    UUID merchant = newCustomer("BRL");

    assertThatThrownBy(() -> insertHold(payer, merchant, "VOIDED", null))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("closed_holds_record_who_closed_them");
    assertThatThrownBy(() -> insertHold(payer, merchant, "ACTIVE", "ops"))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("closed_holds_record_who_closed_them");
  }

  private void assertAppendOnly(String sql, UUID param) {
    var statement = jdbc.sql(sql);
    if (param != null) {
      statement = statement.param(param);
    }
    var finalStatement = statement;
    assertThatThrownBy(finalStatement::update)
        .isInstanceOf(DataAccessException.class)
        .hasMessageContaining("append-only");
  }

  /** Commits a deposit with postings and balances that agree, keeping the shared ledger valid. */
  private UUID committedDeposit(UUID customer, long amount) {
    UUID txId = UUID.randomUUID();
    tx.executeWithoutResult(
        status -> {
          jdbc.sql("SELECT id FROM accounts WHERE id IN (?, ?) ORDER BY id FOR UPDATE")
              .params(BRL_SETTLEMENT, customer)
              .query(UUID.class)
              .list();
          long settlementAfter =
              jdbc.sql("UPDATE accounts SET balance = balance - ? WHERE id = ? RETURNING balance")
                  .params(amount, BRL_SETTLEMENT)
                  .query(Long.class)
                  .single();
          long customerAfter =
              jdbc.sql("UPDATE accounts SET balance = balance + ? WHERE id = ? RETURNING balance")
                  .params(amount, customer)
                  .query(Long.class)
                  .single();
          insertTransaction(txId, "DEPOSIT", "BRL", null);
          insertPosting(txId, BRL_SETTLEMENT, -amount, settlementAfter);
          insertPosting(txId, customer, amount, customerAfter);
        });
    return txId;
  }

  private UUID newCustomer(String currency) {
    UUID id = UUID.randomUUID();
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.sql(
            "INSERT INTO accounts (id, owner_id, type, currency, created_at, updated_at) "
                + "VALUES (?, 'db-guards', 'CUSTOMER', ?, ?, ?)")
        .params(id, currency, now, now)
        .update();
    return id;
  }

  private void setFunds(UUID account, long balance, long held) {
    jdbc.sql("UPDATE accounts SET balance = ?, held_amount = ? WHERE id = ?")
        .params(balance, held, account)
        .update();
  }

  private void insertTransaction(UUID id, String type, String currency, UUID reverses) {
    jdbc.sql(
            "INSERT INTO ledger_transactions"
                + " (id, type, currency, reverses_transaction_id, initiated_by, created_at)"
                + " VALUES (?, ?, ?, ?, 'tester', ?)")
        .params(id, type, currency, reverses, Timestamp.from(Instant.now()))
        .update();
  }

  private void insertHold(UUID account, UUID destination, String status, String closedBy) {
    Timestamp now = Timestamp.from(Instant.now());
    jdbc.sql(
            "INSERT INTO holds (id, account_id, destination_account_id, currency, amount, status,"
                + " expires_at, authorized_by, closed_by, created_at, updated_at)"
                + " VALUES (?, ?, ?, 'BRL', 100, ?, ?, 'ops', ?, ?, ?)")
        .params(UUID.randomUUID(), account, destination, status, now, closedBy, now, now)
        .update();
  }

  private void insertPosting(UUID txId, UUID account, long amount) {
    insertPosting(txId, account, amount, 0);
  }

  private void insertPosting(UUID txId, UUID account, long amount, long balanceAfter) {
    jdbc.sql(
            "INSERT INTO postings (transaction_id, account_id, amount, balance_after, created_at) "
                + "VALUES (?, ?, ?, ?, ?)")
        .params(txId, account, amount, balanceAfter, Timestamp.from(Instant.now()))
        .update();
  }

  private int countTransactions(UUID id) {
    return jdbc.sql("SELECT count(*) FROM ledger_transactions WHERE id = ?")
        .param(id)
        .query(Integer.class)
        .single();
  }
}
