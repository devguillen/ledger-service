package dev.guillen.ledger.adapters.out.persistence;

import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.instant;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.timestamp;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.uuid;

import dev.guillen.ledger.application.account.StatementEntry;
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.LedgerException;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.transaction.Entry;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.Posting;
import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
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

  /**
   * One round trip for the transaction and all its postings: this runs while account rows are
   * locked, so every saved round trip shortens the time other requests wait on those locks.
   */
  @Override
  public void insert(LedgerTransaction tx, List<Entry> entries) {
    Map<String, Object> params = new HashMap<>();
    params.put("id", tx.id().value());
    params.put("type", tx.type().name());
    params.put("currency", tx.currency().name());
    params.put("description", tx.description());
    params.put("reverses", tx.reverses() == null ? null : tx.reverses().value());
    params.put("initiatedBy", tx.initiatedBy().subject());
    params.put("createdAt", timestamp(tx.createdAt()));
    StringJoiner rows = new StringJoiner(", ");
    for (int i = 0; i < entries.size(); i++) {
      Entry entry = entries.get(i);
      rows.add(
          "(%d, CAST(:account%d AS uuid), CAST(:amount%d AS bigint), CAST(:after%d AS bigint))"
              .formatted(i, i, i, i));
      params.put("account" + i, entry.accountId().value());
      params.put("amount" + i, entry.amount());
      params.put("after" + i, entry.balanceAfter());
    }
    try {
      jdbc.sql(
              """
              WITH tx AS (
                INSERT INTO ledger_transactions
                  (id, type, currency, description, reverses_transaction_id, initiated_by, created_at)
                VALUES (:id, :type, :currency, :description, CAST(:reverses AS uuid), :initiatedBy,
                        :createdAt)
                RETURNING id, created_at
              )
              INSERT INTO postings (transaction_id, account_id, amount, balance_after, created_at)
              SELECT tx.id, v.account_id, v.amount, v.balance_after, tx.created_at
              FROM tx, (VALUES %s) AS v(ord, account_id, amount, balance_after)
              ORDER BY v.ord
              """
                  .formatted(rows))
          .params(params)
          .update();
    } catch (DuplicateKeyException e) {
      if (String.valueOf(e.getMessage()).contains(REVERSED_ONCE_INDEX)) {
        throw new LedgerException(
            ErrorCode.TRANSACTION_ALREADY_REVERSED,
            "Transaction " + tx.reverses() + " has already been reversed");
      }
      throw e;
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
            SELECT id, type, currency, description, reverses_transaction_id, initiated_by, created_at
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
                  new Actor(rs.getString("initiated_by")),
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
