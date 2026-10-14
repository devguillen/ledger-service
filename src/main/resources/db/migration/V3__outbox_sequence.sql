-- Publish outbox events in insertion order. created_at has millisecond resolution and ties used to be
-- broken by random UUID bits, so two events of one hold written in the same millisecond could leave
-- in either order. Rows of one aggregate are inserted under that aggregate's row lock, so sequence
-- order equals commit order per aggregate.
--
-- Online-safe: an identity column would rewrite the table (seven days of events) while blocking
-- every money movement. A nullable column plus a sequence default only touches the catalog, and
-- replicas of the previous version, which do not know the column, get the default. The ALTER
-- needs an exclusive lock, so it gives up after the lock timeout rather than queue requests.
SET LOCAL lock_timeout = '${ddlLockTimeout}';

CREATE SEQUENCE outbox_events_seq;
ALTER TABLE outbox_events ADD COLUMN seq bigint;
ALTER TABLE outbox_events ALTER COLUMN seq SET DEFAULT nextval('outbox_events_seq');
ALTER SEQUENCE outbox_events_seq OWNED BY outbox_events.seq;

-- Events still waiting to be published take their place in the old order. Published events are
-- never claimed again, so they keep a NULL seq until the retention purge removes them.
WITH pending AS (
  SELECT id, row_number() OVER (ORDER BY created_at, id) AS position
  FROM outbox_events
  WHERE published_at IS NULL
)
UPDATE outbox_events o SET seq = pending.position FROM pending WHERE o.id = pending.id;
SELECT setval('outbox_events_seq', (SELECT COALESCE(max(seq), 0) + 1 FROM outbox_events), false);
