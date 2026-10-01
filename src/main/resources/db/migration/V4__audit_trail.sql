-- Audit trail: who initiated every transaction and who authorized and closed every hold. The value is
-- the JWT subject of the caller, or 'system' for the service's own jobs (hold expiry). Rows written
-- before this migration carry 'unknown'. Adding a column with a constant default only touches the
-- catalog, so the append-only triggers on ledger_transactions do not fire.
ALTER TABLE ledger_transactions ADD COLUMN initiated_by varchar(255) NOT NULL DEFAULT 'unknown';
ALTER TABLE ledger_transactions ALTER COLUMN initiated_by DROP DEFAULT;
CREATE INDEX ledger_transactions_initiated_by_idx ON ledger_transactions (initiated_by, created_at);

ALTER TABLE holds ADD COLUMN authorized_by varchar(255) NOT NULL DEFAULT 'unknown';
ALTER TABLE holds ALTER COLUMN authorized_by DROP DEFAULT;
ALTER TABLE holds ADD COLUMN closed_by varchar(255);
UPDATE holds SET closed_by = 'unknown' WHERE status <> 'ACTIVE';
ALTER TABLE holds ADD CONSTRAINT closed_holds_record_who_closed_them
  CHECK ((status = 'ACTIVE') = (closed_by IS NULL));
