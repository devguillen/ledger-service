package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.support.TestcontainersConfig;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Migrations must upgrade a database that already holds money, not only build an empty one. Each
 * test migrates a fresh database to an older version, writes rows the way that version did, then
 * runs the remaining migrations.
 */
class MigrationUpgradeIT {

  private static final UUID BRL_SETTLEMENT =
      UUID.fromString("00000000-0000-7000-8000-000000000986");

  private final DataSource dataSource = TestcontainersConfig.freshDatabase();
  private final JdbcClient jdbc = JdbcClient.create(dataSource);

  @Test
  void theAuditTrailMigrationMarksExistingRowsAsUnknown() {
    migrateTo("3");
    UUID customer = UUID.randomUUID();
    UUID merchant = UUID.randomUUID();
    UUID deposit = UUID.randomUUID();
    UUID activeHold = UUID.randomUUID();
    UUID voidedHold = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO accounts (id, owner_id, type, currency, balance, held_amount, created_at,
                                  updated_at)
            VALUES (?, 'alice', 'CUSTOMER', 'BRL', 100, 30, now(), now()),
                   (?, 'shop', 'CUSTOMER', 'BRL', 0, 0, now(), now())
            """)
        .params(customer, merchant)
        .update();
    jdbc.sql("UPDATE accounts SET balance = -100 WHERE id = ?").param(BRL_SETTLEMENT).update();
    jdbc.sql(
            "INSERT INTO ledger_transactions (id, type, currency, created_at)"
                + " VALUES (?, 'DEPOSIT', 'BRL', now())")
        .param(deposit)
        .update();
    jdbc.sql(
            """
            INSERT INTO postings (transaction_id, account_id, amount, balance_after, created_at)
            VALUES (?, ?, -100, -100, now()), (?, ?, 100, 100, now())
            """)
        .params(deposit, BRL_SETTLEMENT, deposit, customer)
        .update();
    jdbc.sql(
            """
            INSERT INTO holds (id, account_id, destination_account_id, currency, amount, status,
                               expires_at, created_at, updated_at)
            VALUES (?, ?, ?, 'BRL', 30, 'ACTIVE', now() + interval '1 hour', now(), now()),
                   (?, ?, ?, 'BRL', 20, 'VOIDED', now() + interval '1 hour', now(), now())
            """)
        .params(activeHold, customer, merchant, voidedHold, customer, merchant)
        .update();

    migrateTo("latest");

    assertThat(column("initiated_by", "ledger_transactions", deposit)).isEqualTo("unknown");
    assertThat(column("authorized_by", "holds", activeHold)).isEqualTo("unknown");
    assertThat(column("closed_by", "holds", activeHold)).isNull();
    assertThat(column("authorized_by", "holds", voidedHold)).isEqualTo("unknown");
    assertThat(column("closed_by", "holds", voidedHold)).isEqualTo("unknown");
    // The backfill default is gone: from now on every new transaction must name its author.
    assertThatThrownBy(
            () ->
                jdbc.sql(
                        "INSERT INTO ledger_transactions (id, type, currency, created_at)"
                            + " VALUES (?, 'DEPOSIT', 'BRL', now())")
                    .param(UUID.randomUUID())
                    .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("initiated_by");
  }

  private void migrateTo(String version) {
    Flyway.configure().dataSource(dataSource).target(version).load().migrate();
  }

  private String column(String column, String table, UUID id) {
    List<String> values =
        jdbc.sql("SELECT " + column + " FROM " + table + " WHERE id = ?")
            .param(id)
            .query(String.class)
            .list();
    assertThat(values).hasSize(1);
    return values.getFirst();
  }
}
