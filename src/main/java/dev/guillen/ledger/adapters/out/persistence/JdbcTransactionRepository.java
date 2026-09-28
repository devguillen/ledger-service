package dev.guillen.ledger.adapters.out.persistence;

import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.instant;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.timestamp;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.uuid;

import dev.guillen.ledger.application.account.StatementEntry;
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.Entry;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.Posting;
import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.sql.Types;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcTransactionRepository implements TransactionRepository {

  private static final String REVERSED_ONCE_INDEX = "ledger_transactions_reversed_once";

  private final JdbcClient jdbc;

  JdbcTransactionRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(LedgerTransaction tx, List<Entry> entries) {
    try {
      jdbc.sql(
              """
              INSERT INTO ledger_transactions
                (id, type, currency, description, reverses_transaction_id, created_at)
              VALUES (:id, :type, :currency, :description, :reverses, :createdAt)
              """)
          .param("id", tx.id().value())
          .param("type", tx.type().name())
          .param("currency", tx.currency().name())
          .param("description", tx.description())
          .param("reverses", tx.reverses() == null ? null : tx.reverses().value(), Types.OTHER)
          .param("createdAt", timestamp(tx.createdAt()))
          .update();
    } catch (DuplicateKeyException e) {
      if (String.valueOf(e.getMessage()).contains(REVERSED_ONCE_INDEX)) {
        throw new LedgerException(
            ErrorCode.TRANSACTION_ALREADY_REVERSED,
            "Transaction " + tx.reverses() + " has already been reversed");
      }
      throw e;
    }
    for (Entry entry : entries) {
      jdbc.sql(
              """
              INSERT INTO postings (transaction_id, account_id, amount, balance_after, created_at)
              VALUES (:transactionId, :accountId, :amount, :balanceAfter, :createdAt)
              """)
          .param("transactionId", tx.id().value())
          .param("accountId", entry.accountId().value())
          .param("amount", entry.amount())
          .param("balanceAfter", entry.balanceAfter())
          .param("createdAt", timestamp(tx.createdAt()))
          .update();
    }
  }

  @Override
  public Optional<LedgerTransaction> findById(TransactionId id) {
    List<Posting> postings =
        jdbc.sql("SELECT account_id, amount FROM postings WHERE transaction_id = :id ORDER BY seq")
            .param("id", id.value())
            .query(
                (rs, row) ->
                    new Posting(new AccountId(uuid(rs, "account_id")), rs.getLong("amount")))
            .list();
    return jdbc.sql(
            """
            SELECT id, type, currency, description, reverses_transaction_id, created_at
            FROM ledger_transactions WHERE id = :id
            """)
        .param("id", id.value())
        .query(
            (rs, row) -> {
              UUID reverses = uuid(rs, "reverses_transaction_id");
              return new LedgerTransaction(
                  new TransactionId(uuid(rs, "id")),
                  TransactionType.valueOf(rs.getString("type")),
                  CurrencyCode.valueOf(rs.getString("currency")),
                  postings,
                  rs.getString("description"),
                  reverses == null ? null : new TransactionId(reverses),
                  instant(rs, "created_at"));
            })
        .optional();
  }

  @Override
  public Optional<TransactionId> findReversalOf(TransactionId id) {
    return jdbc.sql("SELECT id FROM ledger_transactions WHERE reverses_transaction_id = :id")
        .param("id", id.value())
        .query((rs, row) -> new TransactionId(uuid(rs, "id")))
        .optional();
  }

  @Override
  public List<StatementEntry> findStatement(AccountId accountId, Long beforeSeq, int limit) {
    return jdbc.sql(
            """
            SELECT p.seq, p.transaction_id, t.type, p.amount, p.balance_after, t.description, p.created_at
            FROM postings p
            JOIN ledger_transactions t ON t.id = p.transaction_id
            WHERE p.account_id = :accountId AND p.seq < :beforeSeq
            ORDER BY p.seq DESC
            LIMIT :limit
            """)
        .param("accountId", accountId.value())
        .param("beforeSeq", beforeSeq == null ? Long.MAX_VALUE : beforeSeq)
        .param("limit", limit)
        .query(
            (rs, row) ->
                new StatementEntry(
                    rs.getLong("seq"),
                    new TransactionId(uuid(rs, "transaction_id")),
                    TransactionType.valueOf(rs.getString("type")),
                    rs.getLong("amount"),
                    rs.getLong("balance_after"),
                    rs.getString("description"),
                    instant(rs, "created_at")))
        .list();
  }
}
