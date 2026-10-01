-- Holds closed before the audit trail existed. In its own migration so that the long UPDATE does not
-- run under the ACCESS EXCLUSIVE lock that V5's ALTER TABLE holds until its transaction ends: here it
-- takes only row locks on closed holds, which nothing updates any more.
UPDATE holds SET closed_by = 'unknown' WHERE status <> 'ACTIVE' AND closed_by IS NULL;

-- Checks every existing row without blocking reads or writes (SHARE UPDATE EXCLUSIVE).
ALTER TABLE holds VALIDATE CONSTRAINT closed_holds_record_who_closed_them;
