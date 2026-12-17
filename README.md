# Ledger Service

[![CI](https://github.com/devguillen/ledger-service/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/devguillen/ledger-service/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devguillen/ledger-service/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/devguillen/ledger-service/actions/workflows/codeql.yml)
![Java 25](https://img.shields.io/badge/Java-25-f89820)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-336791)
![Kafka 4](https://img.shields.io/badge/Kafka-4-231f20)

**English** · [Português](README.pt-BR.md)

The backend of a digital wallet, built on a **double-entry ledger**. Customers open accounts and
send money to each other; operators deposit, place card-style holds, capture or void them, and
reverse transactions. The hard part is what it refuses to do: spend the same money twice, pay twice
on a retry, lose an event, or let a balance drift without anyone noticing.

![The bundled Grafana dashboard during the load test](docs/images/grafana.png)

<sub>The bundled Grafana dashboard during the load test described below.</sub>

## The claims, and the evidence

| Claim | Evidence |
|---|---|
| No double spend | 50 withdrawals of 100 hit an account holding 1,000 at the same moment: exactly 10 succeed |
| A retry never pays twice | 30 identical requests at once: one transaction, 29 replays |
| Correct under load | 19,800 transfers at 60 per second on a GitHub-hosted runner: 0 errors, p95 of 12 ms, and all 26,600 transactions of the run balance to the cent ([load test](docs/load-test.md)) |
| Deploys without downtime | A replica of the old version answered 3,001 of 3,001 transfers while the new one migrated the same database |
| The tests notice mistakes | 192 bugs injected into the domain by mutation testing: 191 caught, and the last one changes nothing |
| The quick start works | CI starts the whole stack below and runs the demo on every change |

## How it fits together

```mermaid
flowchart TB
  client["Customers and operators"] -->|"REST + JWT<br/>Idempotency-Key"| web
  subgraph service["ledger-service"]
    direction LR
    web["Web adapter"] --> app["Use cases"] --> domain["Domain<br/>pure Java"]
    relay["Outbox relay"]
  end
  app -->|"one transaction: balances,<br/>postings, event, key"| pg[("PostgreSQL")]
  pg --> relay
  relay -->|"in order,<br/>at least once"| kafka[["Kafka"]]
```

Everything a request changes commits in **one database transaction**: the balances, the journal
entry, the event to publish and the idempotency key. ArchUnit keeps the dependencies pointing
inwards. More diagrams, including the life of a transfer, are in
[docs/architecture.md](docs/architecture.md); the design spec and the implementation plans are in
[docs/superpowers](docs/superpowers).

**Short on time? Read these four:**

1. [`JdbcAccountRepository.lockAll`](src/main/java/dev/guillen/ledger/adapters/out/persistence/JdbcAccountRepository.java):
   the one query that prevents both double spends and deadlocks
   ([ADR-0002](docs/adr/0002-pessimistic-ordered-row-locking.md) explains why).
2. [`IdempotencyService`](src/main/java/dev/guillen/ledger/application/idempotency/IdempotencyService.java):
   why a retry is safe even if the first attempt crashed halfway.
3. [`ConcurrencyIT`](src/test/java/dev/guillen/ledger/concurrency/ConcurrencyIT.java): the races,
   run against a real PostgreSQL.
4. [The load test](docs/load-test.md): how profiling doubled throughput, from 88 to 174 transfers/s.

## The hard problems

| Problem | How it is solved | Proof |
|---|---|---|
| Two requests spend the same money | Rows locked with `SELECT … ORDER BY id FOR NO KEY UPDATE` in one DB transaction ([ADR-0002](docs/adr/0002-pessimistic-ordered-row-locking.md)) | `ConcurrencyIT`: 50 parallel withdrawals of 100 from 1,000 → exactly 10 succeed |
| Deadlocks between opposing transfers | Locks always taken in ascending id order; holds before accounts | Removing the `ORDER BY` makes the test fail with Postgres "deadlock detected" |
| Retries pay twice | Idempotency key claimed **inside** the business transaction ([ADR-0003](docs/adr/0003-idempotency-semantics.md)) | 30 identical concurrent requests → one transaction, 29 replays |
| Money created or destroyed | Signed postings sum to zero, checked in the domain and again by a deferred DB trigger at commit ([ADR-0004](docs/adr/0004-signed-double-entry-minor-units.md)) | Property-based test: 1,000 random operation sequences keep every invariant |
| History rewritten | Append-only tables (triggers block `UPDATE`/`DELETE`/`TRUNCATE`); corrections are reversals | `DatabaseGuardsIT` |
| Events lost, phantom or out of order | Transactional outbox + single-publisher relay to Kafka, at least once, ordered per aggregate ([ADR-0005](docs/adr/0005-transactional-outbox.md)) | `OutboxRelayIT` consumes the real topic |

<details>
<summary><b>Seven more</b>: strict input, reconciliation, audit trail, rolling upgrades, back pressure, monitoring that cannot go quiet, contract drift</summary>

| Problem | How it is solved | Proof |
|---|---|---|
| The service guesses what an ambiguous request meant | Strict JSON: an unknown or repeated field, `"100"` or `10.5` for an amount, `42` for a text, or content after the body is `400`, never coerced. Only JSON is read or written, decided before anything happens (`415`/`406`). One `Idempotency-Key` and each query parameter once | `InputValidationApiIT`, `MediaTypesApiIT`, `AccountsApiIT` |
| Silent drift | Reconciliation job re-derives all invariants and exports a gauge that alerts | `ReconciliationIT` corrupts a balance and expects the alarm |
| "Who moved this money?" | Every transaction records who initiated it and every hold who authorized and closed it; the domain cannot build one without an author ([ADR-0007](docs/adr/0007-audit-trail.md)) | `AuditTrailApiIT` |
| A deploy breaks replicas still on the previous version | Migrations only expand: defaults and a compatibility trigger for the previous version, indexes built `CONCURRENTLY`, constraints added `NOT VALID` and validated later ([runbook](docs/runbook.md#releases-with-migrations)) | `MigrationUpgradeIT` upgrades a populated database, then keeps writing the old way |
| Overload turns into a pile-up | Lock and statement timeouts answer `503 TEMPORARILY_UNAVAILABLE` fast; a retry with the same `Idempotency-Key` is safe; bodies over 64 KB are refused with `413` before they are read | `BackPressureApiIT`, `RequestBodyLimitApiIT` |
| The safety net fails quietly | Reconciliation and the outbox relay export when they last completed, and alerts fire when they stop; a gauge never shows a healthy 0 it did not measure | `MicrometerLedgerMetricsTest`, `OutboxBacklogTest` |
| The API drifts unnoticed | The OpenAPI contract is versioned in [docs/openapi.json](docs/openapi.json); any change is a reviewable diff | `OpenApiContractIT` |

</details>

## Run it

Requirements: Docker. Java 25 is only needed to run the tests outside Docker.

```bash
docker compose up -d --build     # postgres, kafka, identity provider, service, prometheus, grafana
./scripts/demo.sh                # end-to-end tour: accounts, deposit, transfer, retry, hold, reversal
```

![Output of scripts/demo.sh](docs/images/demo.svg)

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
./gradlew check     # needs Docker: formatting, 460+ tests, architecture rules, coverage ≥ 85%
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

This is a portfolio project: it has never handled real money. Out of scope on purpose: currency
exchange, fees, KYC, a frontend and multi-region. Natural next steps, each with a documented path:

- sharded settlement accounts for higher deposit throughput (ADR-0002)
- CDC-based relay (ADR-0005)
- rate limiting at the gateway
