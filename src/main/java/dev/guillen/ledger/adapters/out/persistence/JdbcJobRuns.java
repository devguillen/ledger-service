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
 * row, and the conditions are evaluated against what the winner wrote.
 */
@Repository
class JdbcJobRuns implements JobRuns {

  private final JdbcClient jdbc;

  JdbcJobRuns(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public Optional<Instant> tryStart(
      String job, Instant now, Duration every, Duration abandonAfter) {
    return jdbc.sql(
            """
            INSERT INTO job_runs (job, started_at) VALUES (:job, :now)
            ON CONFLICT (job) DO UPDATE SET started_at = EXCLUDED.started_at, finished_at = NULL
            WHERE job_runs.started_at <= :dueBefore
              AND (job_runs.finished_at IS NOT NULL OR job_runs.started_at <= :abandonedBefore)
            RETURNING started_at
            """)
        .param("job", job)
        .param("now", timestamp(now))
        .param("dueBefore", timestamp(now.minus(every)))
        .param("abandonedBefore", timestamp(now.minus(abandonAfter)))
        .query(OffsetDateTime.class)
        .optional()
        .map(OffsetDateTime::toInstant);
  }

  @Override
  public void finish(String job, Instant startedAt, Instant finishedAt) {
    jdbc.sql(
            "UPDATE job_runs SET finished_at = :finishedAt"
                + " WHERE job = :job AND started_at = :startedAt")
        .param("finishedAt", timestamp(finishedAt))
        .param("job", job)
        .param("startedAt", timestamp(startedAt))
        .update();
  }
}
