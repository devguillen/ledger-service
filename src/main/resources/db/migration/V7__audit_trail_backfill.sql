-- Holds closed before the audit trail existed. In its own migration, outside the transaction of V6's
-- ALTER TABLE, so the UPDATE takes only row locks on closed holds, which nothing updates any more.
-- It rewrites every such row in one statement: on a very large holds table, run the migrations as a
-- separate job before rolling the replicas (see "Releases with migrations" in the runbook).
UPDATE holds SET closed_by = 'unknown' WHERE status <> 'ACTIVE' AND closed_by IS NULL;

-- Checks every existing row without blocking reads or writes (SHARE UPDATE EXCLUSIVE).
ALTER TABLE holds VALIDATE CONSTRAINT closed_holds_record_who_closed_them;
