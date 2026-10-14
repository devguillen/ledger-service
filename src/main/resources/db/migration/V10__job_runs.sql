-- Jobs that should not run on every replica at once (reconciliation scans the whole ledger). A
-- replica claims the next run of a job, and no other can claim it until that run has finished and
-- the job's interval has passed, or the run is presumed dead.
CREATE TABLE job_runs (
  job         varchar(64) PRIMARY KEY,
  started_at  timestamptz NOT NULL,
  finished_at timestamptz
);
