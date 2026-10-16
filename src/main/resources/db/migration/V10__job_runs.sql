-- Jobs that should not run on every replica at once (reconciliation scans the whole ledger). A
-- replica claims the next run of a job, and no other can claim it until that run has finished and
-- the job's interval has passed, or the run has shown no sign of life for long enough to be
-- presumed dead. The outcome of the last completed run is kept here too, so every replica reports
-- the same state of the ledger, whichever replica ran the job.
CREATE TABLE job_runs (
  job          varchar(64) PRIMARY KEY,
  started_at   timestamptz NOT NULL,
  heartbeat_at timestamptz NOT NULL,
  finished_at  timestamptz,
  completed_at timestamptz,
  findings     integer,
  CONSTRAINT job_runs_outcome_is_complete CHECK ((completed_at IS NULL) = (findings IS NULL)),
  CONSTRAINT job_runs_findings_are_counted CHECK (findings >= 0)
);
