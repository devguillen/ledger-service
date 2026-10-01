package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.support.TestcontainersConfig;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Migrations must upgrade a database that already holds money, while replicas of the previous
 * version keep serving traffic (a rolling deploy). Each test migrates a fresh database to the
 * previous release (V2), writes rows the way that release does, runs the remaining migrations, and
 * then keeps writing the old way.
 */
class MigrationUpgradeIT {

  private static final String PREVIOUS_RELEASE = "2";
  private static final UUID BRL_SETTLEMENT =
      UUID.fromString("00000000-0000-7000-8000-000000000986");

  private final TestcontainersConfig.ScratchDatabase database =
      TestcontainersConfig.freshDatabase();
  private final JdbcClient jdbc = JdbcClient.create(database.dataSource());

  @AfterEach
  void dropDatabase() {
    database.drop();
  }

  @Test
  void theAuditTrailMigrationMarksExistingRowsAsUnknown() {
    migrateTo(PREVIOUS_RELEASE);
    Money money = seedMoney();

    migrateTo("latest");

    assertThat(column("initiated_by", "ledger_transactions", money.deposit)).isEqualTo("unknown");
    assertThat(column("authorized_by", "holds", money.activeHold)).isEqualTo("unknown");
    assertThat(column("closed_by", "holds", money.activeHold)).isNull();
    assertThat(column("authorized_by", "holds", money.voidedHold)).isEqualTo("unknown");
    assertThat(column("closed_by", "holds", money.voidedHold)).isEqualTo("unknown");
  }

  /** The previous version knows none of the new columns, and must not start failing. */
  @Test
  void replicasOfThePreviousVersionKeepWritingAfterTheMigration() {
    migrateTo(PREVIOUS_RELEASE);
    Money money = seedMoney();

    migrateTo("latest");

    UUID laterDeposit = UUID.randomUUID();
    insertTransactionTheOldWay(laterDeposit);
    UUID laterHold = insertHoldTheOldWay(money, "ACTIVE");
    jdbc.sql("UPDATE holds SET status = 'VOIDED', updated_at = now() WHERE id = ?")
        .param(money.activeHold)
        .update();
    UUID laterEvent = insertEventTheOldWay();

    assertThat(column("initiated_by", "ledger_transactions", laterDeposit)).isEqualTo("unknown");
    assertThat(column("authorized_by", "holds", laterHold)).isEqualTo("unknown");
    assertThat(column("closed_by", "holds", money.activeHold))
        .as("a hold closed by the previous version")
        .isEqualTo("unknown");
    assertThat(column("seq", "outbox_events", laterEvent)).isNotNull();
  }

  @Test
  void theDatabaseStillRejectsAnActiveHoldThatNamesWhoClosedIt() {
    migrateTo(PREVIOUS_RELEASE);
    Money money = seedMoney();

    migrateTo("latest");

    assertThatThrownBy(
            () ->
                jdbc.sql("UPDATE holds SET closed_by = 'ops' WHERE id = ?")
                    .param(money.activeHold)
                    .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("closed_holds_record_who_closed_them");
    assertThat(
            jdbc.sql(
                    "SELECT convalidated FROM pg_constraint"
                        + " WHERE conname = 'closed_holds_record_who_closed_them'")
                .query(Boolean.class)
                .single())
        .as("validated against the existing rows too")
        .isTrue();
  }

  @Test
  void eventsWaitingToBePublishedKeepTheirOrder() {
    migrateTo(PREVIOUS_RELEASE);
    UUID aggregate = UUID.randomUUID();
    // Written in the opposite order of their timestamps: physical order must not decide.
    UUID second =
        insertEventTheOldWay(aggregate, "timestamptz '2026-01-01 00:00:00.002+00'", false);
    UUID first = insertEventTheOldWay(aggregate, "timestamptz '2026-01-01 00:00:00.001+00'", false);
    UUID alreadyPublished =
        insertEventTheOldWay(aggregate, "timestamptz '2026-01-01 00:00:00+00'", true);

    migrateTo("latest");

    UUID later = insertEventTheOldWay();
    assertThat(seq(first)).isLessThan(seq(second));
    assertThat(seq(second)).isLessThan(seq(later));
    assertThat(column("seq", "outbox_events", alreadyPublished))
        .as("published events are never claimed again, so they are not rewritten")
        .isNull();
  }

  /** New indexes are built without blocking writes; the previous version's indexes stay for it. */
  @Test
  void newIndexesAreValidAndThePreviousVersionKeepsItsOwn() {
    migrateTo("latest");

    Map<String, Boolean> valid =
        jdbc.sql(
                "SELECT c.relname, i.indisvalid FROM pg_index i"
                    + " JOIN pg_class c ON c.oid = i.indexrelid")
            .query(
                rs -> {
                  Map<String, Boolean> indexes = new java.util.HashMap<>();
                  while (rs.next()) {
                    indexes.put(rs.getString(1), rs.getBoolean(2));
                  }
                  return indexes;
                });

    assertThat(valid)
        .containsEntry("outbox_unpublished_seq_idx", true)
        .containsEntry("ledger_transactions_initiated_by_idx", true)
        .containsEntry("accounts_owner_listing_idx", true)
        .containsEntry("outbox_unpublished_idx", true)
        .containsEntry("accounts_owner_idx", true);
  }

  private record Money(
      UUID customer, UUID merchant, UUID deposit, UUID activeHold, UUID voidedHold) {}

  /** A customer with a deposit, an active hold and a voided hold, as the previous release wrote. */
  private Money seedMoney() {
    UUID customer = UUID.randomUUID();
    UUID merchant = UUID.randomUUID();
    UUID deposit = UUID.randomUUID();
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
    insertTransactionTheOldWay(deposit);
    jdbc.sql(
            """
            INSERT INTO postings (transaction_id, account_id, amount, balance_after, created_at)
            VALUES (?, ?, -100, -100, now()), (?, ?, 100, 100, now())
            """)
        .params(deposit, BRL_SETTLEMENT, deposit, customer)
        .update();
    Money money = new Money(customer, merchant, deposit, null, null);
    return new Money(
        customer,
        merchant,
        deposit,
        insertHoldTheOldWay(money, "ACTIVE"),
        insertHoldTheOldWay(money, "VOIDED"));
  }

  private void insertTransactionTheOldWay(UUID id) {
    jdbc.sql(
            "INSERT INTO ledger_transactions (id, type, currency, created_at)"
                + " VALUES (?, 'DEPOSIT', 'BRL', now())")
        .param(id)
        .update();
  }

  private UUID insertHoldTheOldWay(Money money, String status) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO holds (id, account_id, destination_account_id, currency, amount, status,
                               expires_at, created_at, updated_at)
            VALUES (?, ?, ?, 'BRL', 10, ?, now() + interval '1 hour', now(), now())
            """)
        .params(id, money.customer, money.merchant, status)
        .update();
    return id;
  }

  private UUID insertEventTheOldWay() {
    return insertEventTheOldWay(UUID.randomUUID(), "now()", false);
  }

  private UUID insertEventTheOldWay(UUID aggregate, String createdAt, boolean published) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            "INSERT INTO outbox_events"
                + " (id, aggregate_type, aggregate_id, event_type, payload, created_at, published_at)"
                + " VALUES (?, 'TEST', ?, 'TestEvent', '{}'::jsonb, "
                + createdAt
                + ", "
                + (published ? "now()" : "NULL")
                + ")")
        .params(id, aggregate)
        .update();
    return id;
  }

  /** Configured like the application: see {@code spring.flyway} in application.yml. */
  private void migrateTo(String version) {
    Flyway.configure()
        .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
        .dataSource(database.dataSource())
        .target(version)
        .load()
        .migrate();
  }

  private long seq(UUID event) {
    return Long.parseLong(column("seq", "outbox_events", event));
  }

  private String column(String column, String table, UUID id) {
    List<String> values =
        jdbc.sql("SELECT " + column + "::text FROM " + table + " WHERE id = ?")
            .param(id)
            .query(String.class)
            .list();
    assertThat(values).hasSize(1);
    return values.getFirst();
  }
}
