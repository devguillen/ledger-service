package dev.guillen.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.port.JobRuns;
import dev.guillen.ledger.support.IntegrationTest;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** A job that should not run on every replica at once is claimed through the database. */
class JdbcJobRunsIT extends IntegrationTest {

  private static final Duration EVERY = Duration.ofMinutes(5);
  private static final Duration SILENCE = Duration.ofMinutes(15);
  private static final Instant T0 = Instant.parse("2026-10-14T12:00:00Z");

  @Autowired JobRuns runs;

  private final String job = "job-" + UUID.randomUUID();

  @Test
  void eachRunIsClaimedOnceAndTheNextOnlyWhenItIsDue() {
    assertThat(runs.tryStart(job, T0, EVERY, SILENCE)).contains(T0);
    assertThat(runs.tryStart(job, T0.plusSeconds(1), EVERY, SILENCE)).as("still running").isEmpty();

    runs.finish(job, T0, T0.plusSeconds(30));

    assertThat(runs.tryStart(job, T0.plusSeconds(60), EVERY, SILENCE))
        .as("finished, but the next run is not due yet")
        .isEmpty();
    assertThat(runs.tryStart(job, T0.plus(EVERY), EVERY, SILENCE)).contains(T0.plus(EVERY));
  }

  @Test
  void aRunThatNeverFinishesIsTakenOverOnceItIsPresumedDead() {
    runs.tryStart(job, T0, EVERY, SILENCE);

    assertThat(runs.tryStart(job, T0.plus(Duration.ofMinutes(10)), EVERY, SILENCE)).isEmpty();
    assertThat(runs.tryStart(job, T0.plus(SILENCE), EVERY, SILENCE)).contains(T0.plus(SILENCE));
  }

  /** A long run stays its replica's for as long as it shows signs of life. */
  @Test
  void aRunThatKeepsBeatingIsNotTakenOver() {
    runs.tryStart(job, T0, EVERY, SILENCE);
    Instant beat = T0.plus(Duration.ofMinutes(10));
    runs.heartbeat(job, T0, beat);

    assertThat(runs.tryStart(job, T0.plus(SILENCE), EVERY, SILENCE)).isEmpty();
    assertThat(runs.tryStart(job, beat.plus(SILENCE), EVERY, SILENCE)).contains(beat.plus(SILENCE));
  }

  /** Every replica reads what the last completed run found; a failed run changes nothing. */
  @Test
  void theOutcomeOfTheLastCompletedRunIsKeptUntilAnotherRunCompletes() {
    assertThat(runs.lastOutcome(job)).isEmpty();

    runs.tryStart(job, T0, EVERY, SILENCE);
    runs.complete(job, T0, new JobRuns.Outcome(T0.plusSeconds(30), 3));
    assertThat(runs.lastOutcome(job)).contains(new JobRuns.Outcome(T0.plusSeconds(30), 3));

    Instant failed = T0.plus(EVERY);
    assertThat(runs.tryStart(job, failed, EVERY, SILENCE)).contains(failed);
    runs.finish(job, failed, failed.plusSeconds(5));
    assertThat(runs.lastOutcome(job)).contains(new JobRuns.Outcome(T0.plusSeconds(30), 3));

    Instant next = failed.plus(EVERY);
    assertThat(runs.tryStart(job, next, EVERY, SILENCE)).contains(next);
    runs.complete(job, next, new JobRuns.Outcome(next.plusSeconds(20), 0));
    assertThat(runs.lastOutcome(job)).contains(new JobRuns.Outcome(next.plusSeconds(20), 0));
    assertThat(runs.tryStart(job, next.plusSeconds(60), EVERY, SILENCE))
        .as("a completed run is finished: the next one is due an interval after it started")
        .isEmpty();
    assertThat(runs.tryStart(job, next.plus(EVERY), EVERY, SILENCE)).isPresent();
  }

  /** A run presumed dead that completes after all must not overwrite the run that replaced it. */
  @Test
  void aRunThatWasTakenOverCannotFinishOrCompleteTheRunThatReplacedIt() {
    runs.tryStart(job, T0, EVERY, SILENCE);
    Instant takeover = T0.plus(SILENCE);
    assertThat(runs.tryStart(job, takeover, EVERY, SILENCE)).contains(takeover);

    runs.complete(job, T0, new JobRuns.Outcome(takeover.plusSeconds(1), 9));
    runs.heartbeat(job, T0, takeover.plus(Duration.ofMinutes(10)));

    assertThat(runs.lastOutcome(job)).isEmpty();
    assertThat(runs.tryStart(job, takeover.plus(EVERY), EVERY, SILENCE))
        .as("the replacing run is still running")
        .isEmpty();
    assertThat(runs.tryStart(job, takeover.plus(SILENCE), EVERY, SILENCE))
        .as("the old run's heartbeat did not keep the replacing run alive")
        .isPresent();
  }

  @Test
  void replicasClaimingAtTheSameTimeGetExactlyOneRun() throws Exception {
    var start = new CountDownLatch(1);
    Callable<Optional<Instant>> claim =
        () -> {
          start.await();
          return runs.tryStart(job, T0, EVERY, SILENCE);
        };

    try (var pool = Executors.newFixedThreadPool(4)) {
      var claims = java.util.stream.Stream.generate(() -> pool.submit(claim)).limit(4).toList();
      start.countDown();
      long granted = 0;
      for (var result : claims) {
        granted += result.get(30, TimeUnit.SECONDS).isPresent() ? 1 : 0;
      }
      assertThat(granted).isEqualTo(1);
    }
  }
}
