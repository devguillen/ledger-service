-- The account listing pages through an owner's customer accounts in id order (ids are time-ordered
-- UUIDv7), so it needs (owner_id, id). The old (owner_id, created_at) index served the unpaginated
-- listing and has no other reader.
CREATE INDEX accounts_owner_listing_idx ON accounts (owner_id, id) WHERE type = 'CUSTOMER';
DROP INDEX accounts_owner_idx;
