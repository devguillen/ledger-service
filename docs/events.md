# Ledger events

`ledger-service` publishes every state change to Kafka through a transactional outbox
([ADR-0005](adr/0005-transactional-outbox.md)). An event is written in the same database
transaction as the change it describes, so an event exists if and only if the change committed.

These events are for internal consumers (notifications, analytics, fraud, search). They carry audit
fields (`initiatedBy`, `authorizedBy`, ...) that the public API hides from customers
([ADR-0007](adr/0007-audit-trail.md)).

## Delivery contract

| Property | Guarantee |
|---|---|
| Topic | `ledger.events.v1` (configurable via `ledger.outbox.topic`) |
| Record key | the aggregate id (account, transaction or hold id) |
| Headers | `event-id` (same as `eventId`), `event-type` (same as `eventType`) |
| Delivery | **at least once**. A relay crash between send and mark re-sends events, so consumers must deduplicate by `eventId`. |
| Ordering | **per aggregate**: events with the same key go to the same partition, in commit order. Only one replica publishes at a time (an advisory lock), so replicas cannot overtake each other. One exception: while a release is rolling out from a version that published from every replica (before the advisory lock), an old and a new replica may still publish at the same time. There is no order across aggregates. For example, a capture's `TransactionPosted` (keyed by the transaction) may arrive before or after its `HoldCaptured` (keyed by the hold). |
| Latency | normally under a second (the relay polls every 500 ms). While Kafka is down, events wait in the outbox, and the `ledger_outbox_pending` and `ledger_outbox_oldest_age_seconds` gauges grow; nothing is lost. |

## Envelope

Every record value is a JSON envelope:

```json
{
  "eventId": "01929c4e-8f3a-7b1e-9d4c-2f6a8b0e5d17",
  "eventType": "TransactionPosted",
  "schemaVersion": 1,
  "occurredAt": "2026-09-30T14:03:07.412Z",
  "aggregateType": "TRANSACTION",
  "aggregateId": "01929c4e-8f39-7c02-a5e1-6b3d9f0c4a88",
  "data": { "...": "the event payload, below" }
}
```

- `occurredAt` is the time of the change as the service recorded it inside the transaction (UTC,
  ISO-8601). It is slightly earlier than the commit itself.
- Money is in integer **minor units** (cents): `1050` in BRL is R$ 10.50. Posting amounts are
  signed: credits are positive, debits negative, and the postings of a transaction sum to zero
  ([ADR-0004](adr/0004-signed-double-entry-minor-units.md)).
- Actor fields hold the caller's JWT subject. `system` means the service itself, and no token may
  claim that subject.

## Versioning

- **Additive changes** (a new field, a new event type) keep `schemaVersion` as it is. Consumers
  must ignore fields and event types they do not know.
- **Breaking changes** (removing or renaming a field, changing a type or a meaning) bump
  `schemaVersion` and are announced before release. Consumers should reject or park versions they
  do not understand rather than guess.

## Event catalog

### `AccountOpened` (aggregate `ACCOUNT`)

| Field | Type | Notes |
|---|---|---|
| `accountId` | uuid | |
| `ownerId` | string | JWT subject of the customer who opened it |
| `currency` | string | `BRL`, `USD` or `EUR` |
| `occurredAt` | timestamp | |

### `TransactionPosted` (aggregate `TRANSACTION`)

Emitted for every committed transaction: deposits, withdrawals, transfers, hold captures and
reversals.

| Field | Type | Notes |
|---|---|---|
| `transactionId` | uuid | |
| `type` | string | `DEPOSIT`, `WITHDRAWAL`, `TRANSFER`, `HOLD_CAPTURE` or `REVERSAL` |
| `currency` | string | |
| `postings` | array | `[{ "accountId": uuid, "amount": long }]`, signed minor units summing to zero |
| `reversesTransactionId` | uuid or null | set only on a `REVERSAL` |
| `description` | string or null | free text from the client, at most 500 characters |
| `initiatedBy` | string | who asked for it. Events written before the audit trail existed do not have this field |
| `occurredAt` | timestamp | |

### `HoldAuthorized` (aggregate `HOLD`)

| Field | Type | Notes |
|---|---|---|
| `holdId` | uuid | |
| `accountId` | uuid | the account whose funds are reserved |
| `destinationAccountId` | uuid | who receives the money on capture |
| `currency` | string | |
| `amount` | long | reserved amount, minor units |
| `expiresAt` | timestamp | |
| `authorizedBy` | string | |
| `occurredAt` | timestamp | |

### `HoldCaptured` (aggregate `HOLD`)

The money moves in the `TransactionPosted` event of `captureTransactionId`.

| Field | Type | Notes |
|---|---|---|
| `holdId`, `accountId`, `destinationAccountId`, `currency`, `amount` | | as in `HoldAuthorized` |
| `capturedAmount` | long | at most `amount`; the rest is released |
| `captureTransactionId` | uuid | |
| `capturedBy` | string | |
| `occurredAt` | timestamp | |

### `HoldVoided` (aggregate `HOLD`)

| Field | Type | Notes |
|---|---|---|
| `holdId`, `accountId`, `currency`, `amount` | | as in `HoldAuthorized` |
| `voidedBy` | string | |
| `occurredAt` | timestamp | |

### `HoldExpired` (aggregate `HOLD`)

Emitted by the expiry sweeper, so there is no actor field: an expiry is always `system`.

| Field | Type | Notes |
|---|---|---|
| `holdId`, `accountId`, `currency`, `amount` | | as in `HoldAuthorized` |
| `occurredAt` | timestamp | |
