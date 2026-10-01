-- Publish outbox events in insertion order. created_at has millisecond resolution and ties used to be
-- broken by random UUID bits, so two events of one hold written in the same millisecond could leave
-- in either order. Rows of one aggregate are inserted under that aggregate's row lock, so identity
-- order equals commit order per aggregate.
ALTER TABLE outbox_events ADD COLUMN seq bigint GENERATED ALWAYS AS IDENTITY;

DROP INDEX outbox_unpublished_idx;
CREATE INDEX outbox_unpublished_idx ON outbox_events (seq) WHERE published_at IS NULL;
