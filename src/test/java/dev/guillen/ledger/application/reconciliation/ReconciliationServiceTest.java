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
  private static final Duration SILENCE = Duration.ofMinutes(15);

  private final RecordingMetrics metrics = new RecordingMetrics();
  private final StubQueries queries = new StubQueries();
  private final StubRuns runs = new StubRuns();
  private final ReconciliationService service =
      new ReconciliationService(
          queries, metrics, runs, Clock.fixed(NOW, ZoneOffset.UTC), EVERY, SILENCE);

  /** Every replica tries; only the one that gets the run reconciles. */
  @Test
  void reconcilesOnlyWhenThisReplicaGetsTheRun() {
    runs.granted = false;
    assertThat(service.reconcileIfDue()).isEmpty();
    assertThat(metrics.completions).isEmpty();

    runs.granted = true;
    assertThat(service.reconcileIfDue()).isPresent();
    assertThat(runs.asked).containsOnly(new Claim("reconciliation", NOW, EVERY, SILENCE));
    assertThat(runs.completed).containsExactly(new JobRuns.Outcome(NOW, 0));
    assertThat(runs.finished).isEmpty();
  }

  /**
   * The ledger's state is not a replica's: every replica reports what the last run found, so a
   * repaired ledger clears the alarm on every replica, not only on the one that ran.
   */
  @Test
  void theLastCompletedRunIsReportedWhicheverReplicaRanIt() {
    runs.outcome = new JobRuns.Outcome(NOW.minusSeconds(90), 2);

    service.reportLastOutcome();

    assertThat(metrics.completions).containsExactly(new Completion(2, NOW.minusSeconds(90)));
  }

  @Test
  void nothingIsReportedBeforeAnyRunHasCompleted() {
    service.reportLastOutcome();

    assertThat(metrics.completions).isEmpty();
  }

  /**
   * Otherwise this replica would show a result the others never see, and lose it on the next read.
   */
  @Test
  void aRunReportsItsOutcomeOnlyOnceItIsStored() {
    runs.granted = true;
    queries.held = List.of(new Mismatch(Mismatch.HELD_EQUALS_ACTIVE_HOLDS, "account", "held=1"));

    service.reconcileIfDue();

    assertThat(runs.reportsWhenStored).containsExactly(0);
    assertThat(metrics.completions).containsExactly(new Completion(1, NOW));
  }

  /** A run whose outcome cannot be stored did not complete: it reports nothing and is over. */
  @Test
  void aRunWhoseOutcomeCannotBeStoredFailsAndIsMarkedFinished() {
    runs.granted = true;
    runs.completeFailure = new IllegalStateException("connection refused");

    assertThatThrownBy(service::reconcileIfDue).isSameAs(runs.completeFailure);
    assertThat(metrics.completions).isEmpty();
    assertThat(runs.finished).containsExactly(NOW);
  }

  /** The run that replaced it reports; a run presumed dead that completes after all does not. */
  @Test
  void aRunThatWasTakenOverDoesNotReportItsOutcome() {
    runs.granted = true;
    runs.recorded = false;

    assertThat(service.reconcileIfDue()).isPresent();
    assertThat(metrics.completions).isEmpty();
  }

  /** Signs of life between checks keep a long run from being presumed dead and run twice. */
  @Test
  void aRunShowsSignsOfLifeAfterEachCheck() {
    runs.granted = true;

    service.reconcileIfDue();

    assertThat(runs.heartbeats).hasSize(4);
  }

  /** A failed run is over too: the next replica need not wait for it to be presumed dead. */
  @Test
  void aRunIsMarkedFinishedEvenWhenItFails() {
    runs.granted = true;
    queries.failure = new IllegalStateException("canceling statement due to statement timeout");

    assertThatThrownBy(service::reconcileIfDue).isSameAs(queries.failure);
    assertThat(runs.finished).containsExactly(NOW);
    assertThat(runs.completed).isEmpty();
  }

  /** Failing to mark the run finished must not hide why the run failed. */
  @Test
  void aFailureToMarkAFailedRunFinishedKeepsTheOriginalFailure() {
    runs.granted = true;
    runs.finishFailure = new IllegalStateException("connection refused");
    queries.failure = new IllegalStateException("canceling statement due to statement timeout");

    assertThatThrownBy(service::reconcileIfDue)
        .isSameAs(queries.failure)
        .hasSuppressedException(runs.finishFailure);
  }

  @Test
  void anIntervalOrSilenceThatIsNotPositiveIsRefused() {
    Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    assertThatThrownBy(
            () -> new ReconciliationService(queries, metrics, runs, clock, Duration.ZERO, EVERY))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new ReconciliationService(queries, metrics, runs, clock, EVERY, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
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

  private record Claim(String job, Instant now, Duration every, Duration silence) {}

  private final class StubRuns implements JobRuns {

    boolean granted;
    boolean recorded = true;
    JobRuns.Outcome outcome;
    RuntimeException finishFailure;
    RuntimeException completeFailure;
    final List<Integer> reportsWhenStored = new ArrayList<>();
    final List<Claim> asked = new ArrayList<>();
    final List<Instant> finished = new ArrayList<>();
    final List<Instant> heartbeats = new ArrayList<>();
    final List<JobRuns.Outcome> completed = new ArrayList<>();

    @Override
    public Optional<Instant> tryStart(String job, Instant now, Duration every, Duration silence) {
      asked.add(new Claim(job, now, every, silence));
      return granted ? Optional.of(now) : Optional.empty();
    }

    @Override
    public void heartbeat(String job, Instant startedAt, Instant now) {
      heartbeats.add(now);
    }

    @Override
    public void finish(String job, Instant startedAt, Instant finishedAt) {
      if (finishFailure != null) {
        throw finishFailure;
      }
      finished.add(finishedAt);
    }

    @Override
    public boolean complete(String job, Instant startedAt, JobRuns.Outcome result) {
      if (completeFailure != null) {
        throw completeFailure;
      }
      reportsWhenStored.add(metrics.completions.size());
      completed.add(result);
      return recorded;
    }

    @Override
    public Optional<JobRuns.Outcome> lastOutcome(String job) {
      return Optional.ofNullable(outcome);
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
