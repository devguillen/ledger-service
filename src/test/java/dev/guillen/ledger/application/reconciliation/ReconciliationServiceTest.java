package dev.guillen.ledger.application.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.application.port.JobRuns;
import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReconciliationServiceTest {

  private static final Instant NOW = Instant.parse("2026-10-14T12:00:00Z");

  private static final Duration EVERY = Duration.ofMinutes(5);
  private static final Duration ABANDON_AFTER = Duration.ofHours(1);

  private final RecordingMetrics metrics = new RecordingMetrics();
  private final StubQueries queries = new StubQueries();
  private final StubRuns runs = new StubRuns();
  private final ReconciliationService service =
      new ReconciliationService(
          queries, metrics, runs, Clock.fixed(NOW, ZoneOffset.UTC), EVERY, ABANDON_AFTER);

  /** Every replica tries; only the one that gets the run reconciles. */
  @Test
  void reconcilesOnlyWhenThisReplicaGetsTheRun() {
    runs.granted = false;
    assertThat(service.reconcileIfDue()).isEmpty();
    assertThat(metrics.completions).isEmpty();

    runs.granted = true;
    assertThat(service.reconcileIfDue()).isPresent();
    assertThat(runs.asked).containsOnly(new Claim("reconciliation", NOW, EVERY, ABANDON_AFTER));
    assertThat(runs.finished).containsExactly(NOW);
  }

  /** A failed run is over too: the next replica need not wait for it to be presumed dead. */
  @Test
  void aRunIsMarkedFinishedEvenWhenItFails() {
    runs.granted = true;
    queries.failure = new IllegalStateException("canceling statement due to statement timeout");

    assertThatThrownBy(service::reconcileIfDue).isSameAs(queries.failure);
    assertThat(runs.finished).containsExactly(NOW);
  }

  @Test
  void aFinishedRunReportsItsMismatchesAndWhenItFinished() {
    queries.held = List.of(new Mismatch(Mismatch.HELD_EQUALS_ACTIVE_HOLDS, "account", "held=1"));

    ReconciliationReport report = service.reconcile();

    assertThat(report.mismatches()).hasSize(1);
    assertThat(report.checkedAt()).isEqualTo(NOW);
    assertThat(metrics.completions).containsExactly(new Completion(1, NOW));
  }

  /** A run that could not check everything must not report the ledger as consistent. */
  @Test
  void aRunThatCannotFinishReportsNoCompletion() {
    queries.failure = new IllegalStateException("canceling statement due to statement timeout");

    assertThatThrownBy(service::reconcile).isSameAs(queries.failure);
    assertThat(metrics.completions).isEmpty();
  }

  private record Completion(int mismatches, Instant at) {}

  private record Claim(String job, Instant now, Duration every, Duration abandonAfter) {}

  private static final class StubRuns implements JobRuns {

    boolean granted;
    final List<Claim> asked = new ArrayList<>();
    final List<Instant> finished = new ArrayList<>();

    @Override
    public Optional<Instant> tryStart(
        String job, Instant now, Duration every, Duration abandonAfter) {
      asked.add(new Claim(job, now, every, abandonAfter));
      return granted ? Optional.of(now) : Optional.empty();
    }

    @Override
    public void finish(String job, Instant startedAt, Instant finishedAt) {
      finished.add(finishedAt);
    }
  }

  private static final class RecordingMetrics implements LedgerMetrics {

    final List<Completion> completions = new ArrayList<>();

    @Override
    public void transactionPosted(TransactionType type) {}

    @Override
    public void holdEvent(String event, int count) {}

    @Override
    public void reconciliationCompleted(int mismatches, Instant completedAt) {
      completions.add(new Completion(mismatches, completedAt));
    }
  }

  private static final class StubQueries implements ReconciliationQueries {

    List<Mismatch> held = List.of();
    RuntimeException failure;

    @Override
    public List<Mismatch> balanceVersusPostings() {
      return List.of();
    }

    @Override
    public List<Mismatch> currencyTotals() {
      return List.of();
    }

    @Override
    public List<Mismatch> negativeCustomerFunds() {
      return List.of();
    }

    @Override
    public List<Mismatch> heldVersusActiveHolds() {
      if (failure != null) {
        throw failure;
      }
      return held;
    }
  }
}
