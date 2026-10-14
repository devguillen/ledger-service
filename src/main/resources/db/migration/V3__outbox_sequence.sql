-- Publish outbox events in insertion order. created_at has millisecond resolution and ties used to be
-- broken by random UUID bits, so two events of one hold written in the same millisecond could leave
-- in either order. Rows of one aggregate are inserted under that aggregate's row lock, so sequence
-- order equals commit order per aggregate (the sequence keeps the default CACHE 1).
--
-- Online-safe: an identity column would rewrite the table (seven days of events) while blocking
-- every money movement. A nullable column plus a sequence default only touches the catalog, and
-- replicas of the previous version, which do not know the column, get the default. Events written
-- before this migration keep a NULL seq: they are older than every numbered one, and the relay
-- claims them first, in their old (created_at, id) order. Nothing is rewritten under the lock.
SET LOCAL lock_timeout = '${ddlLockTimeout}';

CREATE SEQUENCE outbox_events_seq;
ALTER TABLE outbox_events ADD COLUMN seq bigint;
ALTER TABLE outbox_events ALTER COLUMN seq SET DEFAULT nextval('outbox_events_seq');
ALTER SEQUENCE outbox_events_seq OWNED BY outbox_events.seq;
