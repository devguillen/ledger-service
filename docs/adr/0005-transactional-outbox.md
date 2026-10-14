# ADR-0005: Transactional outbox with a single-publisher relay

- **Status:** Accepted
- **Date:** 2026-09-25

## Context

Other systems (notifications, fraud, analytics, accounting exports) need to learn about money
movements. Publishing to Kafka directly from a use case creates a dual write:

- If the database commits and the publish fails, an event is lost.
- If the publish succeeds and the commit fails, an event is phantom.

## Decision

- Use cases append events (`AccountOpened`, `TransactionPosted`, `HoldAuthorized`, `HoldCaptured`,
  `HoldVoided`, `HoldExpired`) to an `outbox_events` table **in the same transaction** as the
  business change.
- Every replica runs a relay, but **only one publishes at a time**. A batch starts with
  `pg_try_advisory_xact_lock`; a relay that does not get the lock stands down until its next poll.
  If the publishing replica dies, the lock goes with its connection and another takes over.
  (Amended after code review round 3. Relays used to publish concurrently, separated only by
  `SKIP LOCKED`, so one replica could deliver an aggregate's later event before the earlier one
  that another replica still held.)
- The relay claims the oldest unpublished rows with
  `ORDER BY seq NULLS FIRST, created_at, id LIMIT n FOR UPDATE SKIP LOCKED`, publishes them to the topic
  `ledger.events.v1`, and marks the acknowledged ones published in one statement. `SKIP LOCKED`
  only matters during a rolling deploy from a version that did not take the advisory lock.
  - The producer is idempotent and uses `acks=all`.
  - It hands the whole batch to Kafka without waiting per event (pipelining), then collects
    acknowledgements against **one deadline for the batch**.
  - `max.block.ms` and the send timeout are both a few seconds, so a broker outage holds the
    claim transaction for seconds, not minutes.
- **Failures:**
  - **A synchronous send failure** (for example, no metadata because the broker is down) stops
    the batch, because the following sends would block the same way.
  - **An asynchronous failure** of an event holds back the remaining events of **that aggregate**
    in the batch, so they are re-sent after the failed one instead of overtaking it. Other
    aggregates keep flowing.
  - Every failure records `attempts` and `last_error`, and the next run retries.
  (Revised after code review round 2. The first pipelined version marked only the acknowledged
  prefix, which caused duplicate storms and long blocking during outages.)
- `seq` comes from a sequence, so claim order is insertion order. Rows of one aggregate are
  inserted under that aggregate's row lock, which makes that order the commit order, even when two
  events share a millisecond (`created_at` cannot break such ties). Events written before the
  sequence existed have no `seq`; they are older than every numbered one and are claimed first, in
  their old `(created_at, id)` order, so the migration did not have to rewrite them under a lock.
- **Record key** is the aggregate id. **Headers** are `event-id` and `event-type`. **Value** is an
  envelope: `{eventId, eventType, schemaVersion, occurredAt, aggregateType, aggregateId, data}`.
  `schemaVersion` is bumped on any breaking change to the envelope or a payload; see
  [docs/events.md](../events.md).
- The backlog is exposed as `ledger.outbox.pending`.
  - The relay counts the backlog at the end of every run and the gauge reads that number from
    memory. A scrape never needs a database connection, so metrics stay available while the pool
    is exhausted.
  - Counting on every scrape, the first design, made the target go DOWN exactly when it mattered.
- Published rows are purged after 7 days.

## Consequences

- **Delivery is at least once.** A crash between publish and mark causes a duplicate, so consumers
  deduplicate on `event-id`.
- Relay throughput is that of one publisher (pipelined batches of 100, up to 10 per run). That is
  far above what the write path produces; the scale-out path is CDC, not more relays.
- **Ordering:**
  - Events of one aggregate that are written under that aggregate's row lock are published in
    order.
  - Across aggregates, order follows commit time only approximately.
  - `TransactionPosted` is keyed by transaction id, so events touching one account may land in
    different partitions. A consumer that maintains per-account balances should use the postings'
    account ids and its own ordering, or read balances from the API.
- **Ordering after a failure:** if an event fails with an error that affects only that one
  record, a later event of the same aggregate may already sit in Kafka. The relay re-sends that
  later event after the failed one succeeds, so consumers that deduplicate on `event-id` must keep
  the latest position rather than the first occurrence. A permanently failing (poison) event keeps
  blocking its own aggregate until someone fixes it (runbook).
- The relay holds a database transaction while it talks to Kafka. The time is bounded by one
  batch deadline. At higher volume the next step is logical decoding (Debezium) from the same
  table, with no code changes in the use cases.
