# Ledger Service — Design Spec

- **Date:** 2026-09-25
- **Status:** Approved (autonomous mode; the user delegated all decisions)
- **Author:** Gabriel C. Guillen

## 1. Goal

A backend-only **digital wallet on a double-entry ledger**, built to the standard a
big-tech payments team would expect: correct under concurrency, idempotent,
auditable, observable, and documented. It is a portfolio project. It succeeds if a
senior reviewer can clone the repo, run `docker compose up`, exercise the API, run
the test suite, and find every design decision justified in writing.

### In scope
- Customer accounts per currency; balances in integer minor units.
- Deposits (external money in), withdrawals (money out), and P2P transfers.
- Paginated account statement with a running balance.
- Reversals of posted transactions, done with compensating postings.
- Two-phase holds: authorize → capture (full or partial) / void / expire.
- Idempotency on every mutating endpoint (`Idempotency-Key`).
- JWT authentication (OAuth2 resource server) with owner-based authorization.
- A transactional outbox that publishes domain events to Kafka.
- Observability: Prometheus metrics, Grafana dashboard, structured JSON logs,
  trace ids in logs and error responses, health probes.
- CI (GitHub Actions), a containerized build, a k6 load test, ADRs, a runbook, and a
  bilingual README.

### Out of scope (YAGNI)
Currency exchange, a frontend, multi-region, account freezing/KYC, fees,
interest, rate limiting (documented as a future gateway concern), and sharded
hot accounts (documented in an ADR as the scale-out path).

## 2. Architecture

A **modular monolith with hexagonal architecture** (ports & adapters), shipped as a
single Spring Boot service.

```
adapters/in/web ──► application (use cases + ports) ──► domain (pure Java)
adapters/out/persistence ─┐          ▲
adapters/out/messaging ───┴──────────┘ (implement outbound ports)
```

- `dev.guillen.ledger.domain` — entities, value objects, invariants, and domain
  errors. No Spring, no JDBC, no Jackson.
- `dev.guillen.ledger.application` — use cases (one class per business
  operation), inbound command records, outbound port interfaces, and
  transaction boundaries.
- `dev.guillen.ledger.adapters.in.web` — REST controllers, DTOs, RFC 9457 error
  mapping, security configuration, and request fingerprinting for idempotency.
- `dev.guillen.ledger.adapters.out.persistence` — `JdbcClient` implementations of
  the ports, with explicit SQL.
- `dev.guillen.ledger.adapters.out.messaging` — the outbox relay and Kafka publisher.
- `dev.guillen.ledger.config` — wiring, clock, and scheduling.

**ArchUnit tests enforce these rules:** the domain depends on nothing outside
`java.*`, the application depends only on the domain, and no adapter depends on
another adapter.

### Stack (pinned in the plan)
Java 25, Spring Boot 4.1.x, Gradle 9 (Kotlin DSL, wrapper), PostgreSQL 17,
Flyway, Spring JDBC `JdbcClient` (no JPA), Apache Kafka in KRaft mode, Spring
Security OAuth2 Resource Server, springdoc-openapi, Micrometer + Prometheus,
JUnit, AssertJ, Testcontainers 2, jqwik, ArchUnit, Spotless (google-java-format),
JaCoCo, and k6.

## 3. Domain model

### 3.1 Money and amounts
- `Money(long minorUnits, Currency currency)`. Arithmetic uses `Math.addExact`
  and `Math.subtractExact`, so overflow throws instead of wrapping around.
- API amounts are positive integers in minor units, capped at
  `1_000_000_000_000` per operation.
- Supported currencies are BRL, USD, and EUR. Each has a pre-seeded **system
  settlement account**.

### 3.2 Accounts
- `id` (UUIDv7), `ownerId` (JWT `sub`; `system` for system accounts), `type`
  (`CUSTOMER` | `SYSTEM`), `currency`, `balance` (ledger balance), `heldAmount`,
  and `createdAt`.
- Ids strictly increase within a process: a counter in the UUIDv7 `rand_a` field
  orders ids of the same millisecond, so listings keyed by id follow creation
  order: exactly within a replica, and across replicas as far as their clocks
  agree (amended in the polish round).
- Every account id a client supplies (deposit target, withdrawal source, transfer
  source/destination, hold source/destination) must be a `CUSTOMER` account,
  otherwise `422 INVALID_ACCOUNT_TYPE`. Only the service itself touches system
  accounts.
- `availableBalance = balance − heldAmount`.
- **Sign convention:** each posting carries a signed amount. Credit is `+`,
  debit is `−`. Customer accounts are platform liabilities, so their balances are
  ≥ 0. A settlement account represents external money and normally goes
  negative. System accounts may go negative; customer accounts may not.

### 3.3 Transactions and postings
- A `Transaction` has `id`, `type` (`DEPOSIT`, `WITHDRAWAL`, `TRANSFER`,
  `HOLD_CAPTURE`, `REVERSAL`), `description`, `reversesTransactionId?`,
  `initiatedBy`, `createdAt`, and ≥ 2 `Posting(accountId, signedAmount)`.
- **Audit trail (amended in the polish round, ADR-0007):** `initiatedBy` is the
  JWT `sub` of the caller who caused the transaction. A reversal belongs to
  whoever reversed. Rows written before the audit trail carry `unknown`.
- **Invariant T1:** the postings sum to exactly zero.
- **Invariant T2:** all postings share the currency of their accounts.
- **Invariant T3:** a posting amount is never zero.
- Transactions and postings are **append-only**. Database triggers reject
  `UPDATE`/`DELETE` on both tables.
- Each posting stores `balanceAfter` (the account balance after it applied) and a
  global `seq` (bigserial) used for statement ordering.

| Operation | Postings |
|---|---|
| Deposit X to C | settlement −X, C +X |
| Withdrawal X from C | C −X, settlement +X |
| Transfer X A→B | A −X, B +X |
| Capture Y of hold on A → D | A −Y, D +Y |
| Reversal of T | every posting of T negated |

### 3.4 Holds
- `Hold` has `id`, `accountId`, `destinationAccountId`, `amount`, `status`
  (`ACTIVE` | `CAPTURED` | `VOIDED` | `EXPIRED`), `expiresAt`,
  `captureTransactionId?`, `capturedAmount?`, `authorizedBy`, `closedBy?`,
  `createdAt`, and `updatedAt`.
- `closedBy` is whoever captured or voided the hold, or `system` for an expiry.
  It is set exactly when the hold is no longer `ACTIVE` (DB `CHECK`; amended in
  the polish round).
- **Authorize:** source and destination must be distinct `CUSTOMER` accounts in
  the request currency. Requires `availableBalance ≥ amount`, then adds `amount`
  to `heldAmount`. It writes no postings.
- **Capture(Y), where 0 < Y ≤ amount:** requires `ACTIVE` and `now < expiresAt`.
  It releases the full hold amount from `heldAmount`, posts a `HOLD_CAPTURE`
  transaction for Y, and moves the hold to `CAPTURED`. Any uncaptured remainder is
  released, and only one capture is allowed.
- **Void:** requires `ACTIVE` and `now < expiresAt`. It releases `amount` and moves
  the hold to `VOIDED`.
- **Expire:** a scheduled sweeper moves `ACTIVE` holds with `expiresAt ≤ now` to
  `EXPIRED` and releases them. At or after `expiresAt`, capture and void both fail
  with `HOLD_EXPIRED`, whether or not the sweeper has run yet (amended after code
  review round 1). The response never depends on sweeper timing.
- `expiresInSeconds` accepts 60–604800 (7 days) and defaults to 604800.
- **Invariant H1:** an account's `heldAmount` equals the sum of its `ACTIVE`
  hold amounts.

### 3.5 Reversals
- Operator only. The reversal is a `REVERSAL` transaction that negates every
  posting of the original and sets `reversesTransactionId`.
- A transaction can be reversed at most once (unique index). Reversals
  themselves cannot be reversed.
- If a customer account lacks the available balance to absorb its negated
  posting, the reversal fails with `INSUFFICIENT_FUNDS`. Customer balances never
  go negative.

### 3.6 Global invariants (verified by tests and the reconciliation job)
- **G1:** for each account, `balance == Σ postings.amount`.
- **G2:** for each currency, `Σ balance of all accounts == 0`.
- **G3:** for every customer account, `balance ≥ 0` and `balance − heldAmount ≥ 0`.
  This is also enforced by a DB `CHECK`.
- **G4:** H1 holds for every account.
- **T1** is also enforced in the DB by a deferred constraint trigger that runs at
  commit (defense in depth).

## 4. Consistency and concurrency

- Every mutating use case runs in **one database transaction** at READ COMMITTED.
- Every involved account is locked with
  `SELECT … WHERE id IN (…) ORDER BY id FOR NO KEY UPDATE`. Locks are always
  taken in ascending id order, so two concurrent operations cannot deadlock.
  `NO KEY UPDATE` (amended in the polish round) still excludes other writers but
  not the foreign-key checks of rows that merely reference an account, so
  authorizing a hold locks only the source account and reads the destination.
- Business rules are checked against locked, current rows. Postings, balance
  updates, the outbox event, and the idempotency record all commit atomically.
- **Trade-off (ADR-0002):** hot accounts, such as the settlement account on every
  deposit, serialize. The documented scale-out path is splitting the settlement
  account into N sub-accounts.

## 5. Idempotency

- Every `POST` requires an `Idempotency-Key` header of 1–255 visible ASCII
  characters. A missing, invalid or repeated key returns `400` (repeated amended
  in the hardening round: two header lines used to be joined into one key).
- Keys are scoped per caller (`sub`). The web adapter computes a **request
  fingerprint**, a SHA-256 of method, path, and canonical JSON body.
- Table `idempotency_keys(caller_id, key, fingerprint, resource_type,
  resource_id, created_at)` with PK `(caller_id, key)`. Every endpoint has a fixed
  success status, so the status is not stored.
- Inside the use case transaction, the service runs
  `INSERT … ON CONFLICT DO NOTHING`:
  - **Row inserted:** execute the operation and record the resulting resource.
  - **Conflict with the same fingerprint:** return the stored resource with the
    endpoint's success status and `Idempotent-Replayed: true`. If the original
    request is still in flight, Postgres blocks the insert until it commits, so
    concurrent duplicates also serialize to a single effect.
  - **Conflict with a different fingerprint:** `422 IDEMPOTENCY_KEY_REUSED`.
- **Failures are not recorded.** A rejected request (for example
  `INSUFFICIENT_FUNDS`) rolls back its key along with everything else. It had no
  side effects, so retrying with the same key re-evaluates it. This is a
  deliberate deviation from Stripe (ADR-0003).
- A replay returns the **current** representation of the created resource.
- Keys older than 24 h are purged by a scheduled job.

## 6. API (v1)

All bodies are JSON. Amounts are integer minor units plus an ISO currency code.
Errors use `application/problem+json` (RFC 9457).

| Method & path | Scope | Result |
|---|---|---|
| `POST /v1/accounts` `{currency}` | `wallet` | `201` Account (owned by caller) |
| `GET /v1/accounts?limit=&cursor=` | `wallet` | Caller's accounts, oldest first, paginated |
| `GET /v1/accounts/{id}` | `wallet` (owner) / `ledger:operator` | Account |
| `GET /v1/accounts/{id}/entries?limit=&cursor=` | owner / operator | Statement page, newest first |
| `POST /v1/deposits` `{accountId, amount, currency, description?}` | `ledger:operator` | `201` Transaction |
| `POST /v1/withdrawals` `{accountId, amount, currency, description?}` | owner / operator | `201` Transaction |
| `POST /v1/transfers` `{sourceAccountId, destinationAccountId, amount, currency, description?}` | source owner / operator | `201` Transaction |
| `GET /v1/transactions/{id}` | operator, or owner of any posting account | Transaction |
| `POST /v1/transactions/{id}/reversal` `{reason}` | `ledger:operator` | `201` Transaction |
| `POST /v1/holds` `{accountId, destinationAccountId, amount, currency, expiresInSeconds?}` | `ledger:operator` | `201` Hold |
| `GET /v1/holds/{id}` | operator | Hold |
| `POST /v1/holds/{id}/capture` `{amount}` | `ledger:operator` | `200` Hold |
| `POST /v1/holds/{id}/void` | `ledger:operator` | `200` Hold |

- **Pagination:** keyset on posting `seq` for statements, and on the account id
  for the account listing (amended in the polish round). `cursor` is an opaque
  base64url token with a versioned prefix per listing, so a cursor from one
  listing is rejected by another. `limit` is 1–100 (default 20), and the response
  is `{items, nextCursor}`.
- **Audit fields:** a transaction shows `initiatedBy` to operators only, because
  customers must not learn operator identities or who sent them money. Holds
  (operator-only) show `authorizedBy` and `closedBy`.
- **Contract:** the OpenAPI document is versioned in `docs/openapi.json` and a
  test fails when the served document drifts from it (amended in the polish
  round).
- **Authorization:** a non-operator sees only `CUSTOMER` accounts they own. The
  type check matters because system accounts carry the reserved owner id `system`,
  which a token subject could collide with. Touching any other account gives
  `404` (existence is not leaked).
- **Authentication failures:**
  - A missing or invalid token → `401 UNAUTHENTICATED`. Invalid includes a
    missing, blank, over-255-character or control-character `sub`, the reserved
    subjects `system` and `unknown` (the actors the service records for itself),
    an audience that does not name this service, and a token without `exp`
    (amended in the polish and hardening rounds).
  - A missing scope → `403 ACCESS_DENIED`.
  - These two codes are web-level and are not part of the domain's `ErrorCode`.
- **Bodies are strict JSON:** an unknown field, a field given twice, a number
  where the schema has a string (or the reverse), or content after the body is
  `400 VALIDATION_FAILED`, never coerced or resolved (repeated fields amended in
  the hardening round: the last one used to win).
- **Only JSON** is read or written: another `Content-Type` is `415`, an `Accept`
  that rules out `application/json` is `406`, both decided before the operation
  runs; a query parameter given twice is `400`. Requests Tomcat refuses itself
  (a malformed URI or header) get the same problem body (amended in the
  hardening round: a YAML body skipped the JSON rules, and a 406 came after a
  committed transfer).
- **Free text** (`description`, `reason`) must not contain control characters
  or unpaired UTF-16 surrogates (`400 VALIDATION_FAILED`; surrogates amended in
  the polish round). Its 500-character limit counts Unicode code points, as the
  database column and JSON Schema's `maxLength` do (amended in the hardening
  round: an emoji used to count as two).
- A transfer to self is rejected (`422 SAME_ACCOUNT`). Destinations must be
  `CUSTOMER` accounts.

### Error codes

| Code | HTTP |
|---|---|
| `VALIDATION_FAILED`, `IDEMPOTENCY_KEY_MISSING` | 400 |
| `UNAUTHENTICATED` | 401 |
| `ACCESS_DENIED` | 403 |
| `ACCOUNT_NOT_FOUND`, `TRANSACTION_NOT_FOUND`, `HOLD_NOT_FOUND`, `NOT_FOUND` (unknown route) | 404 |
| `HOLD_NOT_ACTIVE`, `HOLD_EXPIRED`, `TRANSACTION_ALREADY_REVERSED` | 409 |
| `INSUFFICIENT_FUNDS`, `CURRENCY_MISMATCH`, `UNSUPPORTED_CURRENCY`, `SAME_ACCOUNT`, `INVALID_ACCOUNT_TYPE`, `CAPTURE_EXCEEDS_HOLD`, `REVERSAL_NOT_ALLOWED`, `IDEMPOTENCY_KEY_REUSED` | 422 |
| `CONTENT_TOO_LARGE` | 413 (request body over `ledger.http.max-request-body`, 64 KB by default; web-level, refused before the body is read; added in the hardening round) |
| `TEMPORARILY_UNAVAILABLE` | 503 + `Retry-After` (lock/statement timeout, exhausted pool; retry with the same key; added after code review round 2) |
| `INTERNAL_ERROR` | 500 (generic message; details only in logs) |

Every problem body includes `code` and `traceId`.

## 7. Events (transactional outbox → Kafka)

- Table `outbox_events(id, aggregate_type, aggregate_id, event_type, payload
  jsonb, created_at, published_at, attempts, last_error)`. Rows are written in the
  same transaction as the business change.
- **Relay:** a scheduled poller claims batches with
  `… WHERE published_at IS NULL ORDER BY seq NULLS FIRST, created_at, id LIMIT n FOR UPDATE SKIP LOCKED` (`seq` comes from a sequence; amended in the polish round, as ties on `created_at` were broken randomly; events written before the sequence existed have none and go first),
  after taking a transaction-scoped advisory lock, so only one instance publishes
  at a time and per-aggregate order holds with several replicas (amended after
  code review round 3). It sends the batch to topic
  `ledger.events.v1` with key `aggregate_id`, pipelined, waits for the
  acknowledgements within one deadline, and marks acknowledged rows published. A
  failed event holds back the rest of its aggregate, and a send that fails
  synchronously stops the batch. Failures increment `attempts` and record
  `last_error` (amended after code review round 2).
- **Delivery is at-least-once.** Headers carry `event-id` and `event-type` so
  consumers can deduplicate.
- **Events:** `AccountOpened`, `TransactionPosted` (all postings included; it also
  covers reversals and captures), `HoldAuthorized`, `HoldCaptured`,
  `HoldVoided`, and `HoldExpired`.
- Envelope: `{eventId, eventType, schemaVersion, occurredAt, aggregateType,
  aggregateId, data}`. Additive changes keep `schemaVersion` at 1; breaking
  changes bump it. Events carry the actor of the change (`initiatedBy`,
  `authorizedBy`, `capturedBy`, `voidedBy`). The catalog is `docs/events.md`
  (amended in the polish round).
- Published rows older than 7 days are purged.
- **Metrics:** `ledger.outbox.pending`, `ledger.outbox.oldest.age` (how long
  the head of the queue has waited) and `ledger.outbox.observed.timestamp` (when
  the relay last ran), all as observed by each replica (amended in the polish and
  hardening rounds).

## 8. Security

- The service is an OAuth2 resource server that validates JWTs: signature,
  expiry and not-before, issuer, audience (default `ledger-service`), and a
  usable subject. One shared validator is used by the production decoder and by
  the tests (amended in the polish round). Access tokens may be typed `JWT` or
  `at+jwt` (RFC 9068), or not typed; other JOSE types such as DPoP proofs are
  refused (amended in the hardening round).
- **Local development:** `docker compose` runs `mock-oauth2-server` as the issuer.
- **Tests:** tests sign real JWTs with an in-test RSA key.
- Scopes come from the `scope` claim and map to `SCOPE_wallet` and
  `SCOPE_ledger:operator`.
- The service is stateless, with CSRF disabled (no cookies).
- Actuator runs on a separate management port (`8081`) intended for internal
  networks only. Only `health`, `info`, and `prometheus` are exposed.
- The container runs as non-root. Secrets come from environment variables.

## 9. Observability and operations

- **Metrics:** HTTP server metrics, `ledger.transactions.posted{type}`,
  `ledger.holds{event}`, `ledger.outbox.pending`, `ledger.outbox.oldest.age`,
  `ledger.outbox.observed.timestamp`, `ledger.reconciliation.mismatches` and
  `ledger.reconciliation.completed.timestamp`. A gauge that has not been
  measured on a replica yet reports NaN, never a healthy 0 (amended in the
  polish and hardening rounds).
- **Grafana:** a dashboard is provisioned in compose.
- **Logs:** structured JSON (ECS) in the container, with `traceId` and `spanId`.
- **Tracing:** Micrometer Tracing with OpenTelemetry (W3C propagation). The trace
  id appears in every log line and in every problem response body (`traceId`).
- **Reconciliation job:** scheduled; checks G1–G4, logs every mismatch at ERROR,
  and sets the mismatch gauge and its completion time. Replicas take turns: one
  run per interval, claimed in `job_runs`, with a sign of life after each check
  so a killed run is taken over once it has been silent for a check timeout plus
  the interval; each check has its own statement timeout. The outcome of the last
  completed run is stored with the claim, and every replica reports it at start
  and every minute, so the gauges agree across replicas (amended in the
  hardening round).
- **Scheduled jobs:** outbox relay, hold expiry, reconciliation, and cleanup.
  Every job is safe on multiple instances (row locks / SKIP LOCKED, an advisory
  lock for the relay, a claimed run for reconciliation, or read-only). Cleanups
  delete in bounded batches.
- **Probes:** liveness and readiness.
- **Shutdown:** graceful.

## 10. Testing strategy

| Level | What | Tooling |
|---|---|---|
| Unit | Money, posting validation, hold state machine, UUIDv7, cursor codec, fingerprint | JUnit + AssertJ |
| Property | Random sequences of transfers/holds/captures/voids/reversals preserve T1, G1–G4 | jqwik |
| Architecture | Layer dependency rules | ArchUnit |
| Integration | Each endpoint end-to-end over HTTP with real JWTs, Postgres, Kafka | Testcontainers + Spring Boot test |
| Concurrency | Double-spend (exactly N succeed), idempotency races (exactly one effect), random transfer storm then global invariants hold | Integration + executors |
| Events | Outbox rows reach Kafka with correct envelope | Kafka consumer in test |
| DB guards | Append-only triggers, CHECK constraints, deferred sum-zero trigger | Direct SQL in tests |
| Load | Transfer throughput/latency; results documented | k6 (not in CI) |

**Coverage gate:** JaCoCo line coverage ≥ 85% overall, excluding generated code and
configuration classes.

## 11. Delivery

- `Dockerfile`: multi-stage build, layered jar, JRE 25 runtime, non-root user,
  and a healthcheck.
- `docker-compose.yml`: postgres, kafka, mock-oauth2-server, ledger-service,
  prometheus, and grafana.
- **GitHub Actions:** `./gradlew check` (spotless, tests, jacoco gate, archunit)
  and a CodeQL workflow. Dependabot covers gradle, docker, and actions.
- **Docs:** `README.md` + `README.pt-BR.md`, `docs/architecture.md` (Mermaid
  diagrams), ADRs under `docs/adr/`, `docs/runbook.md`, and `docs/load-test.md`.

## 12. ADRs to write

1. Hexagonal modular monolith over microservices.
2. Pessimistic row locking with ordered lock acquisition.
3. Idempotency semantics (success-only recording, current-state replay).
4. Signed-amount double-entry model and integer minor units.
5. Transactional outbox with SKIP LOCKED relay, at-least-once delivery.
6. Spring JDBC over JPA.
