package dev.guillen.ledger.adapters.out.persistence;

import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.instant;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.timestamp;
import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.uuid;

import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.account.AccountType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAccountRepository implements AccountRepository {

  /** The nil UUID sorts before every id, so "after it" means "from the beginning". */
  private static final UUID BEFORE_EVERY_ID = new UUID(0, 0);

  private static final String SELECT =
      "SELECT id, owner_id, type, currency, balance, held_amount, created_at FROM accounts ";

  private final JdbcClient jdbc;

  JdbcAccountRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void insert(Account account) {
    jdbc.sql(
            """
            INSERT INTO accounts (id, owner_id, type, currency, balance, held_amount, created_at, updated_at)
            VALUES (:id, :ownerId, :type, :currency, :balance, :held, :createdAt, :createdAt)
            """)
        .param("id", account.id().value())
        .param("ownerId", account.ownerId())
        .param("type", account.type().name())
        .param("currency", account.currency().name())
        .param("balance", account.balance())
        .param("held", account.heldAmount())
        .param("createdAt", timestamp(account.createdAt()))
        .update();
  }

  @Override
  public Optional<Account> findById(AccountId id) {
    return jdbc.sql(SELECT + "WHERE id = :id")
        .param("id", id.value())
        .query(JdbcAccountRepository::map)
        .optional();
  }

  @Override
  public List<Account> findAllByIds(Collection<AccountId> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(SELECT + "WHERE id IN (:ids) ORDER BY id")
        .param("ids", uuids(ids))
        .query(JdbcAccountRepository::map)
        .list();
  }

  @Override
  public List<Account> findByOwner(String ownerId, AccountId after, int limit) {
    return jdbc.sql(
            SELECT
                + """
                WHERE owner_id = :ownerId AND type = 'CUSTOMER' AND id > :after
                ORDER BY id
                LIMIT :limit
                """)
        .param("ownerId", ownerId)
        .param("after", after == null ? BEFORE_EVERY_ID : after.value())
        .param("limit", limit)
        .query(JdbcAccountRepository::map)
        .list();
  }

  @Override
  public Map<AccountId, Account> lockAll(Collection<AccountId> ids) {
    if (ids.isEmpty()) {
      return Map.of();
    }
    // ORDER BY makes every caller acquire row locks in the same order. NO KEY UPDATE is the
    // precise mode: writers exclude each other, but foreign-key checks from rows that merely
    // reference an account (FOR KEY SHARE) are not blocked.
    List<Account> locked =
        jdbc.sql(SELECT + "WHERE id IN (:ids) ORDER BY id FOR NO KEY UPDATE")
            .param("ids", uuids(ids))
            .query(JdbcAccountRepository::map)
            .list();
    Map<AccountId, Account> byId = new LinkedHashMap<>();
    locked.forEach(account -> byId.put(account.id(), account));
    return byId;
  }

  /** One statement for all accounts: it runs while their rows are locked. */
  @Override
  public void saveBalances(Collection<Account> accounts) {
    if (accounts.isEmpty()) {
      return;
    }
    Map<String, Object> params = new HashMap<>();
    StringJoiner rows = new StringJoiner(", ");
    int i = 0;
    for (Account account : accounts) {
      rows.add(
          "(CAST(:id%d AS uuid), CAST(:balance%d AS bigint), CAST(:held%d AS bigint))"
              .formatted(i, i, i));
      params.put("id" + i, account.id().value());
      params.put("balance" + i, account.balance());
      params.put("held" + i, account.heldAmount());
      i++;
    }
    jdbc.sql(
            """
            UPDATE accounts AS a
            SET balance = v.balance, held_amount = v.held, updated_at = now()
            FROM (VALUES %s) AS v(id, balance, held)
            WHERE a.id = v.id
            """
                .formatted(rows))
        .params(params)
        .update();
  }

  private static List<UUID> uuids(Collection<AccountId> ids) {
    return ids.stream().map(AccountId::value).distinct().toList();
  }

  private static Account map(ResultSet rs, int row) throws SQLException {
    return Account.restore(
        new AccountId(uuid(rs, "id")),
        rs.getString("owner_id"),
        AccountType.valueOf(rs.getString("type")),
        CurrencyCode.valueOf(rs.getString("currency")),
        rs.getLong("balance"),
        rs.getLong("held_amount"),
        instant(rs, "created_at"));
  }
}
