# ADR-0005: Transactional outbox with a SKIP LOCKED relay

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
- A relay claims the oldest unpublished rows with
  `ORDER BY created_at, id LIMIT n FOR UPDATE SKIP LOCKED`, publishes each synchronously to the
  topic `ledger.events.v1`, then marks it published. Publishing waits for the broker with
  `acks=all`, the producer is idempotent, and timeouts are bounded so a broker outage cannot hold
  a database transaction for long.
- The relay stops the batch at the first failure and records `attempts` and `last_error`, so later
  events are not published ahead of a stuck one. The next run retries.
- **Record key** is the aggregate id. **Headers** are `event-id` and `event-type`. **Value** is an
  envelope: `{eventId, eventType, occurredAt, aggregateType, aggregateId, data}`.
- The backlog is exposed as `ledger.outbox.pending`, a gauge counted on scrape through a partial
  index. Published rows are purged after 7 days.

## Consequences

- **Delivery is at least once.** A crash between publish and mark causes a duplicate, so consumers
  deduplicate on `event-id`.
- Several replicas can relay concurrently without double-sending in normal operation, thanks to
  SKIP LOCKED.
- **Ordering:**
  - Events of one aggregate that are written under that aggregate's row lock are published in
    order.
  - Across aggregates, order follows commit time only approximately.
  - `TransactionPosted` is keyed by transaction id, so events touching one account may land in
    different partitions. A consumer that maintains per-account balances should use the postings'
    account ids and its own ordering, or read balances from the API.
- The relay holds a database transaction while it talks to Kafka, which is bounded by the send
  timeout and the batch size. At higher volume the next step is logical decoding (Debezium) from
  the same table, with no code changes in the use cases.
