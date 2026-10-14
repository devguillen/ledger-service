# Architecture

This page shows how the ledger service is built and why it is correct under concurrency. The
design decisions are recorded in the [ADRs](adr/).

## Context

```mermaid
flowchart LR
  customer["Customer app<br/>(scope: wallet)"] -->|REST + JWT| ledger
  operator["Payment rails / back office<br/>(scope: ledger:operator)"] -->|REST + JWT| ledger
  idp["Identity provider<br/>(OAuth2 / OIDC)"] -.->|JWKS| ledger
  ledger["ledger-service"] -->|SQL| pg[(PostgreSQL)]
  ledger -->|events| kafka[[Kafka<br/>ledger.events.v1]]
  kafka --> consumers["Notifications, fraud,<br/>analytics, exports"]
  prom["Prometheus"] -->|scrape :8081| ledger
```

## Components (hexagonal)

```mermaid
flowchart TB
  subgraph in["adapters.in"]
    web["web<br/>controllers, security,<br/>problem details"]
    jobs["scheduling<br/>hold expiry, reconciliation,<br/>key purge"]
  end
  subgraph app["application (use cases + ports)"]
    acc[AccountService]
    mov[MovementService]
    txs[TransactionService]
    hold[HoldService]
    rec[ReconciliationService]
    post[PostingService]
    idem[IdempotencyService]
  end
  subgraph domain["domain (pure Java)"]
    d["Money, Account, LedgerTransaction,<br/>Ledger.post, Hold, events"]
  end
  subgraph out["adapters.out"]
    pers["persistence<br/>JdbcClient repositories"]
    outbox["outbox<br/>writer, relay, scheduler"]
    metrics["metrics<br/>Micrometer"]
    ids["id<br/>UUIDv7"]
  end
  web --> app
  jobs --> app
  app --> domain
  pers -. implements ports .-> app
  outbox -. implements ports .-> app
  metrics -. implements ports .-> app
  ids -. implements ports .-> app
```

ArchUnit enforces the arrows; nothing points the other way.

## A transfer, end to end

```mermaid
sequenceDiagram
  autonumber
  participant C as Client
  participant W as Web adapter
  participant M as MovementService
  participant DB as PostgreSQL
  C->>W: POST /v1/transfers (JWT, Idempotency-Key, body)
  W->>W: validate JWT + scope, strict JSON, fingerprint = sha256(method, path, body)
  W->>M: transfer(caller, key, from, to, money)
  M->>DB: BEGIN
  M->>DB: INSERT idempotency_keys ... ON CONFLICT DO NOTHING
  alt key already committed
    DB-->>M: 0 rows
    M->>DB: SELECT key record
    M-->>W: stored transaction (replayed) or 422 if fingerprint differs
  else first time
    M->>DB: SELECT accounts WHERE id IN (from, to) ORDER BY id FOR NO KEY UPDATE
    M->>M: ownership check, Ledger.post (validate all legs, then apply)
    M->>DB: UPDATE balances, INSERT transaction + postings (balance_after)
    M->>DB: INSERT outbox_events (TransactionPosted)
    M->>DB: UPDATE idempotency_keys SET resource
    M->>DB: COMMIT (deferred trigger re-checks: balanced, single currency)
    M-->>W: transaction
  end
  W-->>C: 201 + Location (+ Idempotent-Replayed: true on replay)
```

## Hold lifecycle

```mermaid
stateDiagram-v2
  [*] --> ACTIVE: authorize (available -= amount)
  ACTIVE --> CAPTURED: capture(y ≤ amount) before deadline\nposts HOLD_CAPTURE for y, releases the rest
  ACTIVE --> VOIDED: void before deadline
  ACTIVE --> EXPIRED: sweeper at/after deadline
  CAPTURED --> [*]
  VOIDED --> [*]
  EXPIRED --> [*]
  note right of ACTIVE
    After the deadline, capture and void answer HOLD_EXPIRED
    whether or not the sweeper has run yet.
  end note
```

Lock order is always **hold → accounts**, both for API calls and for the sweeper (which uses
`SKIP LOCKED`). Transfers lock accounts only, so the lock graph has no cycles.

## Outbox → Kafka

```mermaid
sequenceDiagram
  participant UC as Use case (tx)
  participant DB as outbox_events
  participant R as OutboxRelay (every 500 ms, one publisher at a time)
  participant K as Kafka
  UC->>DB: INSERT event (same transaction as the money change)
  loop up to 10 batches per run
    R->>DB: pg_try_advisory_xact_lock (another replica holds it: stand down)
    R->>DB: SELECT unpublished ORDER BY seq NULLS FIRST LIMIT 100 FOR UPDATE SKIP LOCKED
    R->>K: send every event (key = aggregateId, headers event-id/event-type, envelope)
    Note over R,K: stop issuing sends at the first synchronous failure
    K-->>R: acknowledgements, collected against one batch deadline
    R->>DB: UPDATE published_at for acknowledged events (one statement)
    R->>DB: UPDATE attempts + 1, last_error for failures<br/>(later events of a failed aggregate wait for the next run)
  end
```

## Data model

```mermaid
erDiagram
  accounts ||--o{ postings : "has"
  ledger_transactions ||--|{ postings : "consists of (sum = 0)"
  ledger_transactions ||--o| ledger_transactions : "reversed by (at most once)"
  accounts ||--o{ holds : "reserves"
  holds |o--o| ledger_transactions : "captured as"
  accounts {
    uuid id PK
    varchar owner_id
    varchar type "CUSTOMER | SYSTEM"
    char currency
    bigint balance
    bigint held_amount
  }
  ledger_transactions {
    uuid id PK "append-only"
    varchar type
    char currency
    uuid reverses_transaction_id
    varchar initiated_by "audit: JWT subject"
  }
  postings {
    bigint seq PK "append-only, statement order"
    uuid transaction_id FK
    uuid account_id FK
    bigint amount "signed"
    bigint balance_after
  }
  holds {
    uuid id PK
    uuid account_id FK
    uuid destination_account_id FK
    bigint amount
    varchar status
    timestamptz expires_at
    varchar authorized_by "audit"
    varchar closed_by "audit; system = expiry"
  }
```

Operational tables: `idempotency_keys` (per-caller key, fingerprint, created resource) and
`outbox_events` (event payloads awaiting or after publication, claimed in `seq` order). The event
catalog is in [events.md](events.md).

## Where each guarantee lives

| Guarantee | Enforced by |
|---|---|
| Money is never created or destroyed | `LedgerTransaction` (sum = 0), deferred DB trigger at commit, reconciliation G2 |
| No overdraft, even under concurrency | Row locks + `Account.checkCanApply`, DB `CHECK customer_funds_non_negative` |
| No deadlocks | Ascending-id lock order; hold before accounts |
| Exactly-once effect per request | Idempotency key claimed in the business transaction |
| History cannot be rewritten | Append-only triggers on transactions and postings (incl. `TRUNCATE`) |
| A transaction is reversed at most once | Account locks serialize reversals; partial unique index as backstop |
| Customers see only their own money | `AccessPolicy` (customer accounts they own; 404 otherwise) |
| Events are never lost | Transactional outbox; at-least-once relay |
| Drift is detected | Reconciliation job (G1–G4) → `ledger.reconciliation.mismatches` alert |
| Every movement has an author | `Actor` required by every transaction factory and hold transition; append-only `initiated_by`; `CHECK` on `closed_by` (ADR-0007) |
| The API does not drift unnoticed | `OpenApiContractIT` pins the served document to `docs/openapi.json`; `ContractConformanceIT` checks real responses against it |
| Monitoring cannot go quiet | Reconciliation and relay export when they last completed, the outbox how long its head has waited; `Ledger*Stalled` and `LedgerOutboxStuck` alerts, unit-tested with promtool |
| A request cannot exhaust memory | `RequestBodyLimit` refuses bodies over 64 KB (413) before reading them |
