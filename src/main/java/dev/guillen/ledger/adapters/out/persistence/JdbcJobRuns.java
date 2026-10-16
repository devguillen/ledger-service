package dev.guillen.ledger.adapters.out.persistence;

import static dev.guillen.ledger.adapters.out.persistence.SqlTypes.timestamp;

import dev.guillen.ledger.application.port.JobRuns;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Claims job runs with one atomic upsert: replicas claiming at the same time serialize on the job's
 * row, and the conditions are evaluated against what the winner wrote. Every other statement names
 * the run by its start time, so a run presumed dead cannot touch the run that replaced it.
 */
@Repository
class JdbcJobRuns implements JobRuns {

  private final JdbcClient jdbc;

  JdbcJobRuns(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Instant> tryStart(String job, Instant now, Duration every, Duration silence) {
    return jdbc.sql(
            """
            INSERT INTO job_runs (job, started_at, heartbeat_at) VALUES (:job, :now, :now)
            ON CONFLICT (job) DO UPDATE
              SET started_at = EXCLUDED.started_at,
                  heartbeat_at = EXCLUDED.heartbeat_at,
                  finished_at = NULL
            WHERE job_runs.started_at <= :dueBefore
              AND (job_runs.finished_at IS NOT NULL OR job_runs.heartbeat_at <= :silentSince)
            RETURNING started_at
            """)
        .param("job", job)
        .param("now", timestamp(now))
        .param("dueBefore", timestamp(now.minus(every)))
        .param("silentSince", timestamp(now.minus(silence)))
        .query(OffsetDateTime.class)
        .optional()
        .map(OffsetDateTime::toInstant);
  }

  @Override
  public void heartbeat(String job, Instant startedAt, Instant now) {
    jdbc.sql(
            "UPDATE job_runs SET heartbeat_at = :now"
                + " WHERE job = :job AND started_at = :startedAt AND finished_at IS NULL")
        .param("now", timestamp(now))
        .param("job", job)
        .param("startedAt", timestamp(startedAt))
        .update();
  }

  @Override
  public void finish(String job, Instant startedAt, Instant finishedAt) {
    jdbc.sql(
            "UPDATE job_runs SET finished_at = :finishedAt"
                + " WHERE job = :job AND started_at = :startedAt AND finished_at IS NULL")
        .param("finishedAt", timestamp(finishedAt))
        .param("job", job)
        .param("startedAt", timestamp(startedAt))
        .update();
  }

  @Override
  public boolean complete(String job, Instant startedAt, Outcome outcome) {
    return jdbc.sql(
                """
            UPDATE job_runs
            SET finished_at = :completedAt, completed_at = :completedAt, findings = :findings
            WHERE job = :job AND started_at = :startedAt AND finished_at IS NULL
            """)
            .param("completedAt", timestamp(outcome.completedAt()))
            .param("findings", outcome.findings())
            .param("job", job)
            .param("startedAt", timestamp(startedAt))
            .update()
        == 1;
  }

  @Override
  public Optional<Outcome> lastOutcome(String job) {
    return jdbc.sql(
            "SELECT completed_at, findings FROM job_runs"
                + " WHERE job = :job AND completed_at IS NOT NULL")
        .param("job", job)
        .query(
            (rs, row) ->
                new Outcome(
                    rs.getObject("completed_at", OffsetDateTime.class).toInstant(),
                    rs.getInt("findings")))
        .optional();
  }
}
