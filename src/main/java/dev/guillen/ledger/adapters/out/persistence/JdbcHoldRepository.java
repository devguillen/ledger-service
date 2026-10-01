package dev.guillen.ledger.adapters.out.persistence;

import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.instant;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.nullableLong;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.timestamp;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.uuid;

import dev.guillen.ledger.application.port.HoldRepository;
import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import dev.guillen.ledger.domain.hold.HoldStatus;
import dev.guillen.ledger.domain.transaction.TransactionId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcHoldRepository implements HoldRepository {

  private static final String SELECT =
      """
      SELECT id, account_id, destination_account_id, currency, amount, status, expires_at,
             captured_amount, capture_transaction_id, authorized_by, closed_by, created_at, updated_at
      FROM holds
      """;

  private final JdbcClient jdbc;

  JdbcHoldRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Hold hold) {
    jdbc.sql(
            """
            INSERT INTO holds (id, account_id, destination_account_id, currency, amount, status,
                               expires_at, captured_amount, capture_transaction_id, authorized_by,
                               closed_by, created_at, updated_at)
            VALUES (:id, :accountId, :destinationId, :currency, :amount, :status,
                    :expiresAt, :capturedAmount, :captureTxId, :authorizedBy,
                    :closedBy, :createdAt, :updatedAt)
            """)
        .param("id", hold.id().value())
        .param("accountId", hold.accountId().value())
        .param("destinationId", hold.destinationAccountId().value())
        .param("currency", hold.currency().name())
        .param("amount", hold.amount())
        .param("status", hold.status().name())
        .param("expiresAt", timestamp(hold.expiresAt()))
        .param("capturedAmount", hold.capturedAmount(), Types.BIGINT)
        .param("captureTxId", captureTransactionId(hold), Types.OTHER)
        .param("authorizedBy", hold.authorizedBy().subject())
        .param("closedBy", closedBy(hold), Types.VARCHAR)
        .param("createdAt", timestamp(hold.createdAt()))
        .param("updatedAt", timestamp(hold.updatedAt()))
        .update();
  }

  @Override
  public void update(Hold hold) {
    jdbc.sql(
            """
            UPDATE holds
            SET status = :status, captured_amount = :capturedAmount,
                capture_transaction_id = :captureTxId, closed_by = :closedBy, updated_at = :updatedAt
            WHERE id = :id
            """)
        .param("status", hold.status().name())
        .param("capturedAmount", hold.capturedAmount(), Types.BIGINT)
        .param("captureTxId", captureTransactionId(hold), Types.OTHER)
        .param("closedBy", closedBy(hold), Types.VARCHAR)
        .param("updatedAt", timestamp(hold.updatedAt()))
        .param("id", hold.id().value())
        .update();
  }

  @Override
  public Optional<Hold> findById(HoldId id) {
    return jdbc.sql(SELECT + "WHERE id = :id")
        .param("id", id.value())
        .query(JdbcHoldRepository::map)
        .optional();
  }

  @Override
  public Optional<Hold> lockById(HoldId id) {
    return jdbc.sql(SELECT + "WHERE id = :id FOR UPDATE")
        .param("id", id.value())
        .query(JdbcHoldRepository::map)
        .optional();
  }

  @Override
  public List<Hold> lockDueForExpiry(Instant now, int limit) {
    return jdbc.sql(
            SELECT
                + """
                WHERE status = 'ACTIVE' AND expires_at <= :now
                ORDER BY expires_at, id
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
                """)
        .param("now", timestamp(now))
        .param("limit", limit)
        .query(JdbcHoldRepository::map)
        .list();
  }

  private static UUID captureTransactionId(Hold hold) {
    return hold.captureTransactionId() == null ? null : hold.captureTransactionId().value();
  }

  private static String closedBy(Hold hold) {
    return hold.closedBy() == null ? null : hold.closedBy().subject();
  }

  private static Hold map(ResultSet rs, int row) throws SQLException {
    UUID captureTx = uuid(rs, "capture_transaction_id");
    String closedBy = rs.getString("closed_by");
    return Hold.restore(
        new HoldId(uuid(rs, "id")),
        new AccountId(uuid(rs, "account_id")),
        new AccountId(uuid(rs, "destination_account_id")),
        CurrencyCode.valueOf(rs.getString("currency")),
        rs.getLong("amount"),
        HoldStatus.valueOf(rs.getString("status")),
        instant(rs, "expires_at"),
        nullableLong(rs, "captured_amount"),
        captureTx == null ? null : new TransactionId(captureTx),
        new Actor(rs.getString("authorized_by")),
        closedBy == null ? null : new Actor(closedBy),
        instant(rs, "created_at"),
        instant(rs, "updated_at"));
  }
}
