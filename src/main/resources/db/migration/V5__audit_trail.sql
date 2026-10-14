-- Audit trail: who initiated every transaction and who authorized and closed every hold (ADR-0007).
-- The value is the JWT subject of the caller, or 'system' for the service's own jobs (hold expiry).
-- Rows written before this migration, or by a replica of the previous version during the rolling
-- deploy, carry 'unknown'.
--
-- Online-safe: a column with a constant default only touches the catalog (and does not fire the
-- append-only triggers), and a CHECK added as NOT VALID is not checked against existing rows yet.
-- These statements need locks that block traffic, so they give up after the lock timeout.
SET LOCAL lock_timeout = '${ddlLockTimeout}';

ALTER TABLE ledger_transactions ADD COLUMN initiated_by varchar(255) NOT NULL DEFAULT 'unknown';

ALTER TABLE holds ADD COLUMN authorized_by varchar(255) NOT NULL DEFAULT 'unknown';
ALTER TABLE holds ADD COLUMN closed_by varchar(255);
ALTER TABLE holds ADD CONSTRAINT closed_holds_record_who_closed_them
  CHECK ((status = 'ACTIVE') = (closed_by IS NULL)) NOT VALID;

-- Compatibility with replicas of the previous version, which close holds without naming who did it.
-- This trigger and the two defaults above are removed by the next release (see the runbook).
CREATE FUNCTION holds_closed_by_previous_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.status <> 'ACTIVE' AND NEW.closed_by IS NULL THEN
    NEW.closed_by := 'unknown';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER holds_closed_by_previous_version BEFORE UPDATE ON holds
  FOR EACH ROW EXECUTE FUNCTION holds_closed_by_previous_version();
