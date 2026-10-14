-- "Everything this operator did between T1 and T2" (see the runbook). Built without blocking
-- inserts into the journal; see V4 for why the file starts with a DROP.
DROP INDEX CONCURRENTLY IF EXISTS ledger_transactions_initiated_by_idx;
CREATE INDEX CONCURRENTLY ledger_transactions_initiated_by_idx
  ON ledger_transactions (initiated_by, created_at);
