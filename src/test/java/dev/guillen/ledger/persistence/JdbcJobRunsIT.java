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
  private static final Duration ABANDON_AFTER = Duration.ofHours(1);
  private static final Instant T0 = Instant.parse("2026-10-14T12:00:00Z");

  @Autowired JobRuns runs;

  private final String job = "job-" + UUID.randomUUID();

  @Test
  void eachRunIsClaimedOnceAndTheNextOnlyWhenItIsDue() {
    assertThat(runs.tryStart(job, T0, EVERY, ABANDON_AFTER)).contains(T0);
    assertThat(runs.tryStart(job, T0.plusSeconds(1), EVERY, ABANDON_AFTER))
        .as("still running")
        .isEmpty();

    runs.finish(job, T0, T0.plusSeconds(30));

    assertThat(runs.tryStart(job, T0.plusSeconds(60), EVERY, ABANDON_AFTER))
        .as("finished, but the next run is not due yet")
        .isEmpty();
    assertThat(runs.tryStart(job, T0.plus(EVERY), EVERY, ABANDON_AFTER)).contains(T0.plus(EVERY));
  }

  @Test
  void aRunThatNeverFinishesIsTakenOverOnceItIsPresumedDead() {
    runs.tryStart(job, T0, EVERY, ABANDON_AFTER);

    assertThat(runs.tryStart(job, T0.plus(Duration.ofMinutes(30)), EVERY, ABANDON_AFTER)).isEmpty();
    assertThat(runs.tryStart(job, T0.plus(ABANDON_AFTER), EVERY, ABANDON_AFTER))
        .contains(T0.plus(ABANDON_AFTER));
  }

  @Test
  void replicasClaimingAtTheSameTimeGetExactlyOneRun() throws Exception {
    var start = new CountDownLatch(1);
    Callable<Optional<Instant>> claim =
        () -> {
          start.await();
          return runs.tryStart(job, T0, EVERY, ABANDON_AFTER);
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
