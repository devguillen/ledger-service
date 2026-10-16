package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestcontainersConfig;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Migrations must upgrade a database that already holds money, while replicas of the previous
 * version keep serving traffic (a rolling deploy). Each test migrates a fresh database to the
 * previous release (V2), writes rows the way that release does, runs the remaining migrations, and
 * then keeps writing the old way. Migrations run with the application's own Flyway configuration.
 */
class MigrationUpgradeIT extends IntegrationTest {

  @Autowired Flyway applicationFlyway;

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

  /**
   * An index build waits for every older query in the database, even one on another table, such as
   * a reconciliation scan. Waiting blocks no one, so the deploy must wait too, not fail.
   */
  @Test
  void indexBuildsWaitForLongQueriesInsteadOfFailingTheDeploy() throws Exception {
    migrateTo(PREVIOUS_RELEASE);
    seedMoney();
    CompletableFuture<Long> longQuery =
        CompletableFuture.supplyAsync(
            () ->
                jdbc.sql("SELECT count(*) FROM (SELECT pg_sleep(7)) AS sleeping")
                    .query(Long.class)
                    .single());
    awaitActiveQuery("pg_sleep(7)");

    migrateTo("latest");

    assertThat(longQuery.get(30, TimeUnit.SECONDS)).isEqualTo(1);
    assertThat(
            jdbc.sql("SELECT count(*) FROM pg_index WHERE NOT indisvalid")
                .query(Long.class)
                .single())
        .isZero();
  }

  /**
   * DDL that needs a lock which blocks traffic must give up quickly when a transaction holds a
   * conflicting lock: while it waits, every request on that table queues behind it.
   */
  @Test
  void aMigrationThatNeedsAStrongLockGivesUpInsteadOfQueueingRequests() throws Exception {
    migrateTo(PREVIOUS_RELEASE);
    try (Connection blocker = database.dataSource().getConnection()) {
      blocker.setAutoCommit(false);
      try (Statement insert = blocker.createStatement()) {
        insert.execute(
            "INSERT INTO outbox_events"
                + " (id, aggregate_type, aggregate_id, event_type, payload, created_at)"
                + " VALUES (gen_random_uuid(), 'TEST', gen_random_uuid(), 'TestEvent', '{}', now())");
      }
      CompletableFuture<Void> migration = CompletableFuture.runAsync(() -> migrateTo("latest"));
      try {
        assertThatThrownBy(() -> migration.get(30, TimeUnit.SECONDS))
            .as("gave up instead of queueing behind the open transaction")
            .isInstanceOf(ExecutionException.class)
            .hasStackTraceContaining("lock timeout");
      } finally {
        blocker.rollback();
      }
    }

    migrateTo("latest");

    assertThat(applied()).contains("3", "9");
  }

  /**
   * A migration waiting for a lock delays the requests queued behind it; it must give up before
   * they fail (its lock timeout is below the requests' 3 s), and it must not hold a lock on another
   * table meanwhile: requests to a table it already altered do not wait at all.
   */
  @Test
  void requestsSurviveAMigrationThatWaitsForALock() throws Exception {
    migrateTo(PREVIOUS_RELEASE);
    Money money = seedMoney();
    // Up to the outbox index: an index build would wait for the scan below as well, by design.
    migrateTo("4");
    try (Connection reader = database.dataSource().getConnection()) {
      reader.setAutoCommit(false);
      try (Statement scan = reader.createStatement()) {
        scan.execute("SELECT count(*) FROM holds"); // like a reconciliation scan in progress
      }
      CompletableFuture<Void> migration = CompletableFuture.runAsync(() -> migrateTo("latest"));
      awaitLockWait();

      try (Connection request = database.dataSource().getConnection();
          Statement statement = request.createStatement()) {
        // V5 (ledger_transactions) committed before V6 started waiting for holds.
        statement.execute("SET lock_timeout = '200ms'");
        statement.execute(
            "INSERT INTO ledger_transactions (id, type, currency, created_at)"
                + " VALUES (gen_random_uuid(), 'DEPOSIT', 'BRL', now())");
        // Queued behind V6's lock request until V6 gives up, within the requests' timeout.
        statement.execute("SET lock_timeout = '3s'");
        statement.execute(
            "UPDATE holds SET updated_at = now() WHERE id = '" + money.activeHold + "'");
      } finally {
        assertThatThrownBy(() -> migration.get(30, TimeUnit.SECONDS))
            .hasStackTraceContaining("lock timeout");
        reader.rollback();
      }
    }

    migrateTo("latest");
  }

  /** The pool's 30 s statement timeout would cancel an index build on a large table. */
  @Test
  void migrationsRunWithoutTheRequestPathTimeouts() throws SQLException {
    try (Connection connection =
            applicationFlyway.getConfiguration().getDataSource().getConnection();
        Statement statement = connection.createStatement();
        ResultSet timeout = statement.executeQuery("SHOW statement_timeout")) {
      timeout.next();
      assertThat(timeout.getString(1)).isEqualTo("0");
    }
  }

  /**
   * A migration whose replica died stops soon after instead of building on for nobody: a closed
   * socket is noticed within 10 s, a node or network that vanished within about a minute.
   */
  @Test
  void aMigrationWhoseReplicaVanishedIsStoppedSoon() throws SQLException {
    try (Connection connection =
            applicationFlyway.getConfiguration().getDataSource().getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute(applicationFlyway.getConfiguration().getInitSql());
      assertThat(show(statement, "client_connection_check_interval")).isEqualTo("10s");
      assertThat(show(statement, "tcp_keepalives_idle")).isEqualTo("30");
      assertThat(show(statement, "tcp_keepalives_interval")).isEqualTo("10");
      assertThat(show(statement, "tcp_keepalives_count")).isEqualTo("3");
      assertThat(show(statement, "tcp_user_timeout")).isEqualTo("60000"); // ms
    }
  }

  private static String show(Statement statement, String setting) throws SQLException {
    try (ResultSet value = statement.executeQuery("SHOW " + setting)) {
      value.next();
      return value.getString(1);
    }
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
    assertThat(column("seq", "outbox_events", first))
        .as("written before the sequence: no rewrite under the ALTER's lock")
        .isNull();
    assertThat(column("seq", "outbox_events", second)).isNull();
    assertThat(column("seq", "outbox_events", alreadyPublished)).isNull();
    assertThat(column("seq", "outbox_events", later))
        .as("the previous version's inserts get one from the default")
        .isNotNull();
    assertThat(claimOrder()).containsSubsequence(first, second, later);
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

  /** The application's Flyway configuration, pointed at the scratch database. */
  private void migrateTo(String version) {
    Flyway.configure()
        .configuration(applicationFlyway.getConfiguration())
        .dataSource(database.dataSource())
        .target(version)
        .load()
        .migrate();
  }

  private List<String> applied() {
    return jdbc.sql(
            "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank")
        .query(String.class)
        .list();
  }

  private void awaitLockWait() throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (Instant.now().isBefore(deadline)) {
      long waiting =
          jdbc.sql(
                  "SELECT count(*) FROM pg_stat_activity"
                      + " WHERE datname = current_database() AND wait_event_type = 'Lock'"
                      + " AND wait_event = 'relation'")
              .query(Long.class)
              .single();
      if (waiting > 0) {
        return;
      }
      Thread.sleep(20);
    }
    throw new AssertionError("The migration never waited for a table lock");
  }

  private void awaitActiveQuery(String fragment) throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (Instant.now().isBefore(deadline)) {
      long running =
          jdbc.sql(
                  "SELECT count(*) FROM pg_stat_activity"
                      + " WHERE state = 'active' AND query LIKE ? AND pid <> pg_backend_pid()")
              .param("%" + fragment + "%")
              .query(Long.class)
              .single();
      if (running > 0) {
        return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("The query containing " + fragment + " never started");
  }

  /** The order in which the relay claims unpublished events (OutboxRelay's ORDER BY). */
  private List<UUID> claimOrder() {
    return jdbc.sql(
            "SELECT id FROM outbox_events WHERE published_at IS NULL"
                + " ORDER BY seq NULLS FIRST, created_at, id")
        .query(UUID.class)
        .list();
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
