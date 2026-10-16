package dev.guillen.ledger.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.port.JobRuns;
import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import dev.guillen.ledger.application.reconciliation.Mismatch;
import dev.guillen.ledger.application.reconciliation.ReconciliationReport;
import dev.guillen.ledger.application.reconciliation.ReconciliationService;
import dev.guillen.ledger.domain.transaction.TransactionType;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;

class ReconciliationIT extends IntegrationTest {

  @Autowired ReconciliationService reconciliation;
  @Autowired JdbcClient jdbc;
  @Autowired MeterRegistry meters;
  @Autowired MutableClock clock;
  @Autowired ReconciliationQueries queries;
  @Autowired JobRuns runs;

  @Value("${ledger.jobs.reconciliation-interval:5m}")
  Duration every;

  @Value("${ledger.jobs.reconciliation-timeout:10m}")
  Duration checkTimeout;

  /** Replicas share the work: a run that was just done is not repeated by the next one. */
  @Test
  void aRunThatWasJustDoneIsNotRepeated() {
    clock.advance(Duration.ofHours(2)); // whatever an earlier test claimed is long over

    assertThat(reconciliation.reconcileIfDue()).isPresent();
    assertThat(reconciliation.reconcileIfDue()).isEmpty();
  }

  /**
   * Replicas take turns, so the replica that found drift may not be the one that runs next. Every
   * replica reports the last run, so once the drift is repaired the alarm clears on all of them.
   */
  @Test
  void aReplicaThatDidNotRunReportsWhatTheLastRunFound() {
    clock.advance(Duration.ofHours(2)); // whatever an earlier test claimed is long over
    UUID account = api().fundedAccount(TestJwts.wallet(), "EUR", 1_000);
    corruptBalance(account, 7);
    try {
      assertThat(reconciliation.reconcileIfDue()).isPresent();
      assertThat(mismatchGauge()).isGreaterThanOrEqualTo(2);
    } finally {
      corruptBalance(account, -7);
    }
    clock.advance(Duration.ofMinutes(10));
    var otherReplicaMetrics = new LastCompletion();
    var otherReplica =
        new ReconciliationService(
            queries,
            otherReplicaMetrics,
            runs,
            clock,
            Duration.ofMinutes(5),
            Duration.ofMinutes(15));

    assertThat(otherReplica.reconcileIfDue())
        .hasValueSatisfying(r -> assertThat(r.clean()).isTrue());
    assertThat(reconciliation.reconcileIfDue()).as("not due: the other replica just ran").isEmpty();
    reconciliation.reportLastOutcome(); // every replica does, every minute

    assertThat(mismatchGauge()).isZero();
  }

  /** A run that shows no sign of life for a check timeout plus the interval is presumed dead. */
  @Test
  void aSilentRunIsTakenOverAfterACheckTimeoutPlusTheInterval() {
    clock.advance(Duration.ofHours(2)); // whatever an earlier test claimed is long over
    Instant now = clock.instant();
    Duration silence = checkTimeout.plus(every);

    running(now.minus(Duration.ofHours(1)), now.minus(silence).plusSeconds(60));
    assertThat(reconciliation.reconcileIfDue()).as("silent for a minute less").isEmpty();

    running(now.minus(Duration.ofHours(1)), now.minus(silence));
    assertThat(reconciliation.reconcileIfDue()).isPresent();
  }

  @Test
  void aConsistentLedgerReconcilesCleanly() {
    String alice = TestJwts.wallet();
    UUID from = api().fundedAccount(alice, "USD", 5_000);
    UUID to = api().openAccount(TestJwts.wallet(), "USD").id();
    api().transfer(alice, from, to, 1_234, "USD");

    ReconciliationReport report = reconciliation.reconcile();

    assertThat(report.mismatches()).isEmpty();
    assertThat(report.clean()).isTrue();
  }

  @Test
  void aBalanceThatDisagreesWithItsPostingsIsReported() {
    UUID account = api().fundedAccount(TestJwts.wallet(), "EUR", 1_000);
    corruptBalance(account, 7);
    try {
      ReconciliationReport report = reconciliation.reconcile();

      assertThat(report.clean()).isFalse();
      assertThat(report.mismatches())
          .extracting(Mismatch::invariant, Mismatch::subject)
          .contains(
              org.assertj.core.groups.Tuple.tuple("BALANCE_EQUALS_POSTINGS", account.toString()),
              org.assertj.core.groups.Tuple.tuple("CURRENCY_TOTAL_IS_ZERO", "EUR"));
      assertThat(meters.get("ledger.reconciliation.mismatches").gauge().value())
          .isGreaterThanOrEqualTo(2);
    } finally {
      corruptBalance(account, -7);
    }
    assertThat(reconciliation.reconcile().clean()).isTrue();
    assertThat(meters.get("ledger.reconciliation.mismatches").gauge().value()).isZero();
  }

  @Test
  void heldFundsWithoutAnActiveHoldAreReported() {
    UUID account = api().fundedAccount(TestJwts.wallet(), "BRL", 1_000);
    setHeld(account, 250);
    try {
      assertThat(reconciliation.reconcile().mismatches())
          .extracting(Mismatch::invariant, Mismatch::subject)
          .contains(
              org.assertj.core.groups.Tuple.tuple("HELD_EQUALS_ACTIVE_HOLDS", account.toString()));
    } finally {
      setHeld(account, 0);
    }
  }

  /**
   * Another replica's run, started at {@code startedAt}, last seen alive at {@code heartbeatAt}.
   */
  private void running(Instant startedAt, Instant heartbeatAt) {
    jdbc.sql(
            """
            INSERT INTO job_runs (job, started_at, heartbeat_at)
            VALUES ('reconciliation', :startedAt, :heartbeatAt)
            ON CONFLICT (job) DO UPDATE
              SET started_at = :startedAt, heartbeat_at = :heartbeatAt, finished_at = NULL
            """)
        .param("startedAt", OffsetDateTime.ofInstant(startedAt, ZoneOffset.UTC))
        .param("heartbeatAt", OffsetDateTime.ofInstant(heartbeatAt, ZoneOffset.UTC))
        .update();
  }

  private double mismatchGauge() {
    return meters.get("ledger.reconciliation.mismatches").gauge().value();
  }

  private static final class LastCompletion implements LedgerMetrics {

    Instant completedAt;

    @Override
    public void transactionPosted(TransactionType type) {}

    @Override
    public void holdEvent(String event, int count) {}

    @Override
    public void reconciliationCompleted(int mismatches, Instant completedAt) {
      this.completedAt = completedAt;
    }
  }

  private void corruptBalance(UUID account, long delta) {
    jdbc.sql("UPDATE accounts SET balance = balance + ? WHERE id = ?")
        .params(delta, account)
        .update();
  }

  private void setHeld(UUID account, long held) {
    jdbc.sql("UPDATE accounts SET held_amount = ? WHERE id = ?").params(held, account).update();
  }
}
