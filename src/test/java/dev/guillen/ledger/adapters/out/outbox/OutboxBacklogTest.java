package dev.guillen.ledger.adapters.out.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class OutboxBacklogTest {

  private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final OutboxBacklog backlog = new OutboxBacklog(meters, Clock.fixed(NOW, ZoneOffset.UTC));

  /** A replica that has not run the relay must not report a healthy backlog of zero. */
  @Test
  void isUnknownUntilTheRelayHasObservedIt() {
    assertThat(pending()).isNaN();
    assertThat(observedAt()).isZero();
  }

  @Test
  void reportsWhatTheRelaySawAndWhen() {
    backlog.observed(42);

    assertThat(pending()).isEqualTo(42);
    assertThat(observedAt()).isEqualTo(NOW.getEpochSecond());
  }

  private double pending() {
    return meters.get("ledger.outbox.pending").gauge().value();
  }

  private double observedAt() {
    return meters.get("ledger.outbox.observed.timestamp").gauge().value();
  }
}
