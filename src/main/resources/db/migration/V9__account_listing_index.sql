-- The account listing pages through an owner's customer accounts in id order (ids are time-ordered
-- UUIDv7), so it needs (owner_id, id). Built without blocking balance updates; see V4 for the DROP.
-- The previous index (owner_id, created_at) stays for replicas of the previous version, whose
-- listing still sorts by created_at.
DROP INDEX CONCURRENTLY IF EXISTS accounts_owner_listing_idx;
CREATE INDEX CONCURRENTLY accounts_owner_listing_idx ON accounts (owner_id, id) WHERE type = 'CUSTOMER';
