package dev.guillen.ledger.application.reconciliation;

import java.time.Instant;
import java.util.List;

public record ReconciliationReport(Instant checkedAt, List<Mismatch> mismatches) {

  public ReconciliationReport {
    mismatches = List.copyOf(mismatches);
  }

  public boolean clean() {
    return mismatches.isEmpty();
  }
}
