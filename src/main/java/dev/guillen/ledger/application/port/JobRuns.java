package dev.guillen.ledger.application.port;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Lets one replica at a time run a job that should not run everywhere at once. */
public interface JobRuns {

  /**
   * Claims the next run of {@code job}: granted when its last run started at least {@code every}
   * ago and has finished, or started {@code abandonAfter} ago and is presumed dead. Returns when
   * the granted run started, the token for {@link #finish}.
   */
  Optional<Instant> tryStart(String job, Instant now, Duration every, Duration abandonAfter);

  void finish(String job, Instant startedAt, Instant finishedAt);
}
