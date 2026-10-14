-- Audit trail, part 1: who initiated every transaction (ADR-0007). The value is the JWT subject of the
-- caller. Rows written before this migration, or by a replica of the previous version during the
-- rolling deploy, carry 'unknown'.
--
-- Online-safe: a column with a constant default only touches the catalog, and does not fire the
-- append-only triggers. One table per migration: while a migration waits for a lock it must not
-- hold another one, or everything touching the first table waits too.
SET LOCAL lock_timeout = '${ddlLockTimeout}';

ALTER TABLE ledger_transactions ADD COLUMN initiated_by varchar(255) NOT NULL DEFAULT 'unknown';
