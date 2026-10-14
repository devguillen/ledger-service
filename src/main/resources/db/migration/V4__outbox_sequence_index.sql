-- Serves the relay's claim (WHERE published_at IS NULL ORDER BY seq NULLS FIRST, created_at, id).
-- CONCURRENTLY does not block writes; Flyway runs this file outside a transaction because of it. The
-- DROP makes a retry safe: a build that was interrupted leaves an invalid index behind.
-- The previous index (created_at, id) stays for replicas of the previous version.
DROP INDEX CONCURRENTLY IF EXISTS outbox_unpublished_seq_idx;
CREATE INDEX CONCURRENTLY outbox_unpublished_seq_idx
  ON outbox_events (seq NULLS FIRST, created_at, id) WHERE published_at IS NULL;
