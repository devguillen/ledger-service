-- Audit trail, part 2: who authorized and who closed every hold (ADR-0007). The value is the JWT
-- subject of the caller, or 'system' for the service's own jobs (hold expiry). Rows written before
-- this migration, or by a replica of the previous version during the rolling deploy, carry
-- 'unknown'.
--
-- Online-safe: columns with a constant default or none only touch the catalog, and a CHECK added
-- as NOT VALID is not checked against existing rows yet (V7 validates it).
SET LOCAL lock_timeout = '${ddlLockTimeout}';

ALTER TABLE holds ADD COLUMN authorized_by varchar(255) NOT NULL DEFAULT 'unknown';
ALTER TABLE holds ADD COLUMN closed_by varchar(255);
ALTER TABLE holds ADD CONSTRAINT closed_holds_record_who_closed_them
  CHECK ((status = 'ACTIVE') = (closed_by IS NULL)) NOT VALID;

-- Compatibility with replicas of the previous version, which close holds without naming who did it.
-- This trigger and the defaults are removed by the next release (see the runbook).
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
