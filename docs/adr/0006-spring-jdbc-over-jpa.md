# ADR-0006: Spring JDBC (JdbcClient) instead of JPA

- **Status:** Accepted
- **Date:** 2026-09-25

## Context

The correctness of this service depends on the exact SQL it runs:

- `SELECT ... ORDER BY id FOR NO KEY UPDATE` for deadlock-free locking
- `FOR UPDATE SKIP LOCKED` for sweepers and the relay
- `INSERT ... ON CONFLICT DO NOTHING` for idempotency
- keyset pagination
- append-only tables that must never receive an `UPDATE`

An ORM hides exactly these details. It adds dirty checking that may issue updates we did not ask
for, a first-level cache that can serve stale rows after a lock, and lazy loading. In return it
would save little code, because the domain model is small and the mapping is simple.

## Decision

Use Spring's `JdbcClient` with explicit, named-parameter SQL and hand-written row mappers in the
persistence adapter. Flyway owns the schema through forward-only migrations in
`src/main/resources/db/migration`. Domain objects stay persistence-ignorant (`Account.restore(...)`,
`Hold.restore(...)`).

## Consequences

- Every statement that matters is visible in code review and greppable.
- Mapping code is explicit, and tested by the persistence integration tests against real
  PostgreSQL.
- Database guards (triggers, CHECKs, a deferred constraint trigger, a unique partial index) are
  first-class and tested directly in `DatabaseGuardsIT`.
- Migrations are tested on data, not only on an empty database: `MigrationUpgradeIT` migrates a
  database to the previous release, fills it the way that release did, runs the rest, and then
  keeps writing the old way, as replicas of the previous version do during a rolling deploy.
  `MigrationRulesTest` checks every new migration for the rules that keep it safe to run under
  traffic (concurrent index builds, `NOT VALID` constraints, a lock timeout on blocking DDL).
- Adding an entity costs a small mapper. That is acceptable at this domain size.
