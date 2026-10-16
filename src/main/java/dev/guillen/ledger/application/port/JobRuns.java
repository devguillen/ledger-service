package dev.guillen.ledger.application.port;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Lets one replica at a time run a job that should not run everywhere at once, and keeps what the
 * last completed run found, so every replica can report it.
 */
public interface JobRuns {

  /** What a completed run found: when it completed and how many problems it reported. */
  record Outcome(Instant completedAt, int findings) {}

  /**
   * Claims the next run of {@code job}: granted when its last run started at least {@code every}
   * ago and has finished, or has shown no sign of life for {@code silence} and is presumed dead.
   * Returns when the granted run started, the token for the other methods.
   */
  Optional<Instant> tryStart(String job, Instant now, Duration every, Duration silence);

  /** A sign of life from the run started at {@code startedAt}, if it is still the current run. */
  void heartbeat(String job, Instant startedAt, Instant now);

  /** Ends a run that failed; the outcome of the last completed run stays. */
  void finish(String job, Instant startedAt, Instant finishedAt);

  /**
   * Ends a run that completed and records what it found. False when the run was no longer the
   * current one (presumed dead and replaced), and nothing was recorded.
   */
  boolean complete(String job, Instant startedAt, Outcome outcome);

  /** What the last completed run of {@code job} found, on any replica; empty if none has. */
  Optional<Outcome> lastOutcome(String job);
}
