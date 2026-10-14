package dev.guillen.ledger.application.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.guillen.ledger.application.port.LedgerMetrics;
import dev.guillen.ledger.application.port.ReconciliationQueries;
import dev.guillen.ledger.domain.transaction.TransactionType;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReconciliationServiceTest {

  private static final Instant NOW = Instant.parse("2026-10-14T12:00:00Z");

  private final RecordingMetrics metrics = new RecordingMetrics();
  private final StubQueries queries = new StubQueries();
  private final ReconciliationService service =
      new ReconciliationService(queries, metrics, Clock.fixed(NOW, ZoneOffset.UTC));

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
