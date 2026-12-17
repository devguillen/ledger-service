# Ledger Service

[Português](README.pt-BR.md)

A digital wallet on a **double-entry ledger**. It is built to the standard a payments team at a
large tech company expects: correct under concurrency, idempotent, auditable, observable, and
documented.

- Customers open accounts and move money between them.
- Operators (payment rails, back office) deposit, place card-style holds, capture or void them, and
  reverse transactions.
- Every cent is accounted for by an append-only journal whose postings always sum to zero.

**Stack:** Java 25 · Spring Boot 4.2 · PostgreSQL 17 · Kafka 4 (KRaft) · Flyway · Spring JDBC ·
OAuth2 JWT · Micrometer / Prometheus / Grafana · OpenTelemetry · Testcontainers · jqwik ·
ArchUnit · k6 · GitHub Actions.

## Why it is interesting

| Problem | How it is solved | Proof |
|---|---|---|
| Two requests spend the same money | Rows locked with `SELECT … ORDER BY id FOR NO KEY UPDATE` in one DB transaction ([ADR-0002](docs/adr/0002-pessimistic-ordered-row-locking.md)) | `ConcurrencyIT`: 50 parallel withdrawals of 100 from 1,000 → exactly 10 succeed |
| Deadlocks between opposing transfers | Locks always taken in ascending id order; holds before accounts | Removing the `ORDER BY` makes the test fail with Postgres "deadlock detected" |
| Retries pay twice | Idempotency key claimed **inside** the business transaction ([ADR-0003](docs/adr/0003-idempotency-semantics.md)) | 30 identical concurrent requests → one transaction, 29 replays |
| The service guesses what an ambiguous request meant | Strict JSON: an unknown or repeated field, `"100"` or `10.5` for an amount, `42` for a text, or content after the body is `400`, never coerced. Only JSON is read or written, decided before anything happens (`415`/`406`). One `Idempotency-Key` and each query parameter once | `InputValidationApiIT`, `MediaTypesApiIT`, `AccountsApiIT` |
| Money created or destroyed | Signed postings sum to zero, checked in the domain and again by a deferred DB trigger at commit ([ADR-0004](docs/adr/0004-signed-double-entry-minor-units.md)) | Property-based test: 1,000 random operation sequences keep every invariant |
| History rewritten | Append-only tables (triggers block `UPDATE`/`DELETE`/`TRUNCATE`); corrections are reversals | `DatabaseGuardsIT` |
| Events lost, phantom or out of order | Transactional outbox + single-publisher relay to Kafka, at least once, ordered per aggregate ([ADR-0005](docs/adr/0005-transactional-outbox.md)) | `OutboxRelayIT` consumes the real topic |
| Silent drift | Reconciliation job re-derives all invariants and exports a gauge that alerts | `ReconciliationIT` corrupts a balance and expects the alarm |
| "Who moved this money?" | Every transaction records who initiated it and every hold who authorized and closed it; the domain cannot build one without an author ([ADR-0007](docs/adr/0007-audit-trail.md)) | `AuditTrailApiIT` |
| A deploy breaks replicas still on the previous version | Migrations only expand: defaults and a compatibility trigger for the previous version, indexes built `CONCURRENTLY`, constraints added `NOT VALID` and validated later ([runbook](docs/runbook.md#releases-with-migrations)) | `MigrationUpgradeIT` upgrades a populated database, then keeps writing the old way |
| Overload turns into a pile-up | Lock and statement timeouts answer `503 TEMPORARILY_UNAVAILABLE` fast; a retry with the same `Idempotency-Key` is safe; bodies over 64 KB are refused with `413` before they are read | `BackPressureApiIT`, `RequestBodyLimitApiIT` |
| The safety net fails quietly | Reconciliation and the outbox relay export when they last completed, and alerts fire when they stop; a gauge never shows a healthy 0 it did not measure | `MicrometerLedgerMetricsTest`, `OutboxBacklogTest` |
| The API drifts unnoticed | The OpenAPI contract is versioned in [docs/openapi.json](docs/openapi.json); any change is a reviewable diff | `OpenApiContractIT` |

Architecture diagrams: [docs/architecture.md](docs/architecture.md). Design spec and
implementation plan: [docs/superpowers](docs/superpowers).

## Run it

Requirements: Docker. Java 25 is only needed to run the tests outside Docker.

```bash
docker compose up -d --build     # postgres, kafka, identity provider, service, prometheus, grafana
./scripts/demo.sh                # end-to-end tour: accounts, deposit, transfer, retry, hold, reversal
```

| URL | What |
|---|---|
| http://localhost:18080/swagger-ui.html | API docs (OpenAPI) |
| http://localhost:18081/actuator/health | Health (management port) |
| http://localhost:13000 | Grafana, "Ledger Service" dashboard |
| http://localhost:19090 | Prometheus, with the alert rules loaded |

Get a token from the bundled mock identity provider (`client_id` = `alice`, `bob` or `operator`):

```bash
TOKEN=$(curl -s -X POST http://localhost:18090/default/token \
  -d grant_type=client_credentials -d client_id=alice -d client_secret=x | python3 -c "import sys,json;print(json.load(sys.stdin)['access_token'])")

curl -s -X POST http://localhost:18080/v1/accounts \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"currency":"BRL"}'
```

## API at a glance

All amounts are **integer minor units** (cents). Every `POST` needs an `Idempotency-Key`. Errors
are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details with a stable `code` and the
request's `traceId`.

| Endpoint | Who | What |
|---|---|---|
| `POST /v1/accounts` · `GET /v1/accounts?limit=&cursor=` · `GET /v1/accounts/{id}` | customer | Open, list (oldest first, keyset-paginated) and read own wallets |
| `GET /v1/accounts/{id}/entries?limit=&cursor=` | owner / operator | Statement with running balance, keyset-paginated |
| `POST /v1/transfers` | owner of the source | P2P transfer |
| `POST /v1/withdrawals` | owner | Money out to settlement |
| `POST /v1/deposits` | operator | Money in from settlement |
| `GET /v1/transactions/{id}` | parties / operator | Transaction with its postings |
| `POST /v1/transactions/{id}/reversal` | operator | Compensating transaction; at most once |
| `POST /v1/holds` · `POST /v1/holds/{id}/capture` · `POST /v1/holds/{id}/void` · `GET /v1/holds/{id}` | operator | Two-phase reservation: authorize → capture (partial allowed) / void / expire |

The full contract, with every status code and which response fields are required or nullable, is
[docs/openapi.json](docs/openapi.json) (also served at `/v3/api-docs`); a test checks real responses
against it. Operators see who initiated each transaction (`initiatedBy`); customers do not. Text
limits count characters (Unicode code points), so an emoji counts as one. Every change is also
published to Kafka: see [docs/events.md](docs/events.md).

```json
{
  "type": "https://ledger.guillen.dev/problems/insufficient-funds",
  "title": "Insufficient funds",
  "status": 422,
  "detail": "Account 0199… has insufficient available funds for a debit of 1001",
  "code": "INSUFFICIENT_FUNDS",
  "traceId": "6af548b9eb0f71d9ca568833ae7e4940"
}
```

## Test it

```bash
./gradlew check     # needs Docker: formatting, 400+ tests, architecture rules, coverage ≥ 85%
./gradlew pitest    # mutation testing of the domain; fails below 99 %
```

| Layer | What runs |
|---|---|
| Unit | Money, posting engine, hold state machine, cursors, fingerprints, UUIDv7 |
| Property (jqwik) | Random deposits/withdrawals/transfers/holds/captures/voids/reversals/time jumps keep invariants G1–G4 and T1 |
| Architecture (ArchUnit) | Domain depends on the JDK only; adapters never depend on each other |
| Integration (Testcontainers) | Every endpoint over real HTTP with real RS256 JWTs, PostgreSQL and Kafka |
| Concurrency | 32-thread double spends, idempotency races, transfer storms, hold races |
| Database guards | Append-only triggers, balance trigger, CHECKs, single reversal |
| Migrations | Upgrade of a database populated by the previous release, which then keeps writing; `MigrationRulesTest` lints every new migration for locks that would block traffic |
| API contract | The served OpenAPI document must match [docs/openapi.json](docs/openapi.json), and real responses must conform to it |
| Mutation (PIT) | 191 of 192 mutants of the domain are killed; the survivor is equivalent |
| Alert rules (promtool) | The alerts fire when they should, and stay quiet through a deploy |
| Load (k6) | [docs/load-test.md](docs/load-test.md) |

## Operate it

- **Metrics:** `ledger_transactions_posted_total{type}`, `ledger_holds_total{event}`,
  `ledger_outbox_pending`, `ledger_reconciliation_mismatches`, and the standard HTTP, JVM and pool
  metrics.
- **Alerts:** [ops/prometheus/alerts.yml](ops/prometheus/alerts.yml). Each alert links to the
  [runbook](docs/runbook.md).
- **Logs:** structured ECS JSON in containers. Every line carries `traceId` / `spanId`.
- **Jobs** (safe on every replica): outbox relay (one publisher at a time), hold expiry,
  reconciliation (one replica per interval) and retention purges (in bounded batches, so a backlog
  always drains).
- **Audit:** "who did what" queries are in the [runbook](docs/runbook.md#audit-who-did-what).
- **Supply chain:** every CI action and base image is pinned to an immutable digest (Dependabot
  keeps them current), and CI scans the container image with Trivy and fails on fixable HIGH or
  CRITICAL vulnerabilities.

## Project layout

```
src/main/java/dev/guillen/ledger
├── domain/          pure Java: Money, Account, LedgerTransaction, Ledger, Hold, events
├── application/     use cases + ports (no framework imports)
├── adapters/in/     web (REST, security, errors), scheduling
├── adapters/out/    persistence (JdbcClient), outbox (Kafka), metrics, ids
└── config/          wiring
src/main/resources/db/migration   Flyway schema with DB-level guards
docs/                architecture, ADRs, API contract, events, runbook, load test, spec and plan
ops/                 Prometheus, Grafana and identity provider configuration
```

## Scope and next steps

Out of scope on purpose: currency exchange, fees, KYC, a frontend and multi-region. Natural next
steps, each with a documented path:

- sharded settlement accounts for higher deposit throughput (ADR-0002)
- CDC-based relay (ADR-0005)
- rate limiting at the gateway
