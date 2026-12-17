# Load test: P2P transfers

This test measures how many transfers per second the service sustains, and at what latency, when
it runs on the local `docker compose` stack. It also checks that correctness holds under load:
the ledger invariants must still be satisfied afterwards.

## Setup

| | |
|---|---|
| Tool | k6 2.3.0 (`k6/transfer-load.js`), running in the compose network |
| Workload | Constant arrival rate of `POST /v1/transfers` between random pairs of 50 accounts (25 owned by `alice`, 25 by `bob`), random amounts of 1–1000 cents, a fresh `Idempotency-Key` per request, real RS256 JWTs |
| Success | Only `201 Created` counts. Every account is funded far beyond what a run can spend, so a decline (`422`) is an error too |
| Service | 1 replica, JVM defaults in the container, HikariCP pool of 20, virtual threads |
| Infrastructure | PostgreSQL 17, Kafka 4.3 (KRaft, 1 broker), and the outbox relay running during the test |
| Machine | A single developer laptop runs everything (k6, service, Postgres, Kafka, Prometheus, Grafana) in the Docker Desktop VM: 12 logical CPUs, 8 GB RAM, Windows 11 |

The machine is a deliberately harsh environment. Every component competes for the same CPU and
disk, and every database round trip crosses VM networking. Treat the numbers as a relative
baseline, not as production capacity.

```bash
docker compose up -d --build
docker run --rm --network ledger_default -v "$PWD/k6:/scripts" \
  -e RATE=100 -e DURATION=45s grafana/k6:2.3.0 run /scripts/transfer-load.js
```

## Results

Measured after the optimisations below.

| Target rate | Achieved | p50 | p95 | p99 | Max | Errors |
|---:|---:|---:|---:|---:|---:|---:|
| 100 /s | 96.8 /s | 14 ms | 32 ms | 53 ms | 194 ms | 0 % |
| 150 /s | 145.0 /s | 19 ms | 148 ms | 564 ms | 1.0 s | 0 % |
| 200 /s | 174.1 /s (saturated) | 168 ms | 2.2 s | 4.1 s | 8.6 s | 0 % |

**Re-check after the code review round 2 fixes** (lock/statement timeouts, the latency histogram,
the dedicated job scheduler, the fail-fast relay). The final build was run at 100/s for 45 s after
a warm-up. It achieved 93.8/s with 0 % errors, a p50 of 25 ms, a p95 of 169 ms and a p99 of
324 ms, so every threshold passed. That p95 is higher than the earlier 32 ms. Runs on this shared
laptop vary a lot (other projects' databases were competing for CPU during this run), and the
cause was not isolated. A like-for-like comparison needs dedicated hardware.

**Re-check after the polish round** (audit trail, `FOR NO KEY UPDATE`, single-publisher relay,
patched Tomcat and Jackson), with the stricter checks (only `201` counts):

- **Rolling upgrade under load.** A replica of the previous version (schema V2) served 50
  transfers/s for 60 s while a replica of the new version started and applied migrations V3–V8 to
  the same database (7,000 transactions). The old replica answered 3,000 of 3,000 requests with
  `201`: 0 % errors, a p95 of 16 ms and a maximum of 134 ms. Each migration took 10–44 ms.
  Afterwards the old replica still voided and captured holds, and G1–G4 and the outbox backlog
  were 0.
- **Steady state on the final build.** At 100/s for 45 s after a warm-up: 97.1/s, 0 % errors, a
  p50 of 11 ms, a p95 of 33 ms, a p99 of 174 ms and a maximum of 488 ms. An earlier run of the same
  round measured a p95 of 17 ms and a p99 of 26 ms. The spread is the shared laptop, as before:
  nothing in the polish round changes the transfer path.

**Re-check after the hardening round** (migrations reworked into V3–V10, one table per blocking
file; reconciliation claimed one run per interval; request body limit; strict JSON):

- **Rolling upgrade under load.** On a fresh database, a replica of the previous version (schema
  V2) served 50 transfers/s for 60 s while a replica of the new version started and applied
  V3–V10 to the same database. The old replica answered 3,001 of 3,001 transfers with `201`: 0 %
  errors, a p95 of 46 ms, a p99 of 91 ms and a maximum of 364 ms. Each migration took 13–61 ms.
  Afterwards the old replica still voided and captured holds it had authorized, the new replica
  read them, G1–G4 and the outbox backlog were 0, no index was left invalid, the audit constraint
  was validated, and neither replica logged an error.
- **Steady state on the final build.** At 100/s for 45 s after a warm-up: 94.5/s, 0 % errors
  (4,501 of 4,501), a p50 of 13 ms, a p95 of 22 ms, a p99 of 34 ms and a maximum of 78 ms.

**On a GitHub-hosted runner, with Spring Boot 4.2.0** (4 vCPUs, 16 GB, the whole stack and k6 on the
same machine; a different machine, so not comparable with the table above). k6 sent 60 transfers/s
for 330 s while two loops ran `scripts/demo.sh` without pause, adding deposits, holds, captures and
reversals:

- 19,800 of 19,800 transfers answered `201`: 0 % errors, a p95 of 12 ms and a p99 of 60 ms.
- 26,600 transactions were posted in total. Afterwards G1–G4 were 0, the outbox backlog was 0, and
  all 32,050 events had been published to Kafka.

The dashboard in the README is from this run.

**The knee is about 150 transfers/s on the laptop.** Below it, p95 stays under 150 ms. At 200/s
the service saturates near 175/s. Requests then queue for a pooled connection, and latency grows
while the error rate stays at zero.

**Correctness under load.** After roughly 50,000 transactions from these runs, the reconciliation
queries found:

- **G1:** 0 accounts whose balance differs from the sum of their postings.
- **G2:** 0 currencies whose balances do not sum to zero.
- **G3:** 0 overdrawn customers.
- **G4:** 0 accounts whose held amount differs from their active holds.

The outbox backlog was 0: every event had been published to Kafka.

## What profiling found, and what changed

The first run at 200/s reached only **88 transfers/s with a p95 of 6.2 s**. The investigation went
through four steps:

1. **`docker stats` and `pg_stat_activity`.** Postgres connections were mostly idle, so the
   database itself was not saturated.
2. **HikariCP metrics.** Connection acquisition averaged **2.9 s**, so requests were queueing for
   the pool of 20 connections. Each transaction held its connection far longer than its own SQL
   needed.
3. **JFR on a host JVM.** The actuator thread dump cannot see virtual threads, so the service was
   run on a host JVM for this step. The recording showed most in-transaction time spent in
   Postgres round trips, dominated by `SELECT … FOR UPDATE` waiting on row locks. Every extra round
   trip made *while holding account locks* made other transfers queue behind it.
4. **An experiment with 500 accounts instead of 50.** Throughput barely changed. Contention on the
   test's small account set was not the root cause; the long lock hold time was.

The fix (commit `perf: cut round trips held under account locks`) shortened the critical section
from about 12 round trips to 6:

| Before | After |
|---|---|
| Re-read the new transaction, its postings and its reversal link for the response (3 queries) | Return the transaction as built; only idempotent replays load it |
| One `INSERT` for the transaction plus one per posting | One CTE statement for the transaction and all its postings |
| One `UPDATE` per locked account | One `UPDATE … FROM (VALUES …)` for all of them |
| Outbox relay: send one event, wait for its ack, mark it, repeat | Send the whole batch, then await acks in order; mark the acknowledged prefix in one statement |

The result at the same 200/s target: **88 → 174 transfers/s, and p95 6.2 s → 2.2 s**. At a
sustainable 100/s, p95 is 32 ms.

## Where to go next

- **Remove the idempotency `UPDATE` from the critical section.** Pre-generate the resource id
  before claiming the key and store it in the claim itself. This saves one more round trip under
  lock.
- **Tune the pool size against real Postgres cores.** With virtual threads, the pool is the
  concurrency limit. On dedicated hardware a pool of about 2 × cores is the usual starting point.
- **Scale out.** Replicas scale the API layer; the database is shared. Customer-to-customer
  transfers only lock their own two accounts, so they scale with the number of accounts. Deposits
  and withdrawals serialize on the per-currency settlement account; the path forward is sharded
  settlement sub-accounts (ADR-0002).
- **Move the relay to CDC (Debezium)** if event volume grows past what batched polling handles
  (ADR-0005).
