# Runbook

This runbook is for on-call engineers running `ledger-service`. Each alert in
`ops/prometheus/alerts.yml` links to a section here.

**Golden rule:** never edit `ledger_transactions` or `postings`. They are append-only, and
triggers reject `UPDATE`, `DELETE` and `TRUNCATE`. Money is corrected with a reversal
(`POST /v1/transactions/{id}/reversal`) or a new compensating deposit or withdrawal, so the audit
trail stays intact.

## Quick reference

| What | Where |
|---|---|
| Liveness / readiness | `GET :8081/actuator/health/liveness`, `GET :8081/actuator/health/readiness` |
| Metrics | `GET :8081/actuator/prometheus`, Grafana dashboard "Ledger Service" |
| Trace of a failed request | the `traceId` in the problem response body; search logs for it (every line carries `traceId`) |
| Job switches | `LEDGER_JOBS_ENABLED=false` disables the relay, expiry, reconciliation and purge on that replica |

---

## Reconciliation mismatch

**Alert:** `LedgerReconciliationMismatch` (`ledger_reconciliation_mismatches > 0` on any replica,
within the last 5 minutes).
**Severity: critical.** Money state disagrees with the journal.

1. Find the details. Every mismatch is logged at ERROR:
   ```
   Ledger invariant violated: <INVARIANT> for <account or currency> (<observed values>)
   ```
2. Identify which invariant failed:

   | Invariant | Meaning | Usual cause |
   |---|---|---|
   | `BALANCE_EQUALS_POSTINGS` | a stored balance differs from the sum of its postings | a manual `UPDATE accounts` outside the service, or a restore from inconsistent backups |
   | `CURRENCY_TOTAL_IS_ZERO` | money was created or destroyed in one currency | always paired with the row above |
   | `CUSTOMER_FUNDS_NON_NEGATIVE` | a customer is overdrawn | cannot happen through the service (DB `CHECK`); manual change |
   | `HELD_EQUALS_ACTIVE_HOLDS` | reserved funds drifted from active holds | a manual change to `holds` or `accounts.held_amount` |

3. Recompute one account by hand:
   ```sql
   SELECT a.balance, COALESCE(SUM(p.amount), 0) AS from_postings
   FROM accounts a LEFT JOIN postings p ON p.account_id = a.id
   WHERE a.id = '<account id>' GROUP BY a.balance;
   ```
4. The journal (postings) is the source of truth. Get the repair reviewed **before** you touch
   the row, then apply it in one short transaction.

   Never hold an account lock while people talk. Every request for that account would queue
   behind it (a settlement account serves all deposits and withdrawals). Clients would see `503`
   once the 3 s `lock_timeout` expires, and the pool would fill up.
   ```sql
   -- (a) Read-only: capture the expected value and have a second engineer review it.
   SELECT balance, (SELECT COALESCE(SUM(amount), 0) FROM postings WHERE account_id = '<id>') AS expected
   FROM accounts WHERE id = '<id>';

   -- (b) Apply in one statement (sub-second lock), and only if nothing changed since (a).
   BEGIN;
   SET LOCAL lock_timeout = '2s';
   UPDATE accounts SET balance = (SELECT COALESCE(SUM(amount), 0) FROM postings WHERE account_id = '<id>')
   WHERE id = '<id>' AND balance = <balance seen in (a)>;
   COMMIT;   -- "UPDATE 0" means the row moved on; go back to (a)
   ```
5. The next reconciliation run (every 5 minutes, on whichever replica gets it) clears the gauge,
   every other replica reports that run within a minute, and the alert clears 5 minutes later.
   Write an incident report: how did a balance change without a posting?

## Reconciliation stalled

**Alert:** `LedgerReconciliationStalled` (no replica completed a reconciliation run for an
hour). **Severity: warning.** Nothing is known to be wrong with the money, but drift would go
unnoticed: `ledger_reconciliation_mismatches` only reflects runs that finished, and is `NaN` on a
replica that has not seen one yet.

1. Look for errors from `LedgerJobs.reconcile` in the logs. A run that fails part-way reports
   nothing, by design.
2. **Statement timeout.** The checks scan the whole ledger under their own timeout
   (`ledger.jobs.reconciliation-timeout`, 10 minutes by default, independent of the 30 s request
   timeout). If the ledger has outgrown it, raise it for now. The lasting fix is incremental
   reconciliation on a read replica (see `JdbcReconciliationQueries`).
3. Check that `LEDGER_JOBS_ENABLED` is not `false` on every replica.
4. Replicas take turns: a run is claimed in `job_runs`, and the next is due 5 minutes after the
   last one started. A run shows a sign of life (`heartbeat_at`) after each check; one that has
   been silent for the check timeout plus the interval (15 minutes by default) is presumed dead,
   for example because its replica was killed mid-run, and another replica takes over. The row
   also keeps the outcome of the last completed run, which every replica reports:
   ```sql
   SELECT job, started_at, heartbeat_at, finished_at, completed_at, findings FROM job_runs;
   ```

## Outbox backlog

**Alert:** `LedgerOutboxBacklog` (`max(ledger_outbox_pending) > 1000` for 5 minutes). Consumers are
not receiving events. No money is at risk, because events are durable in Postgres.

**Alert:** `LedgerOutboxRelayStalled` (no replica has run the relay for a minute). The backlog
gauge is what the relay saw on its last run, so with no relay running it says nothing. Check that
`LEDGER_JOBS_ENABLED` is not `false` on every replica, and look for errors from `OutboxScheduler`
in the logs. A replica that never ran the relay reports the backlog as `NaN`, not zero.

**Alert:** `LedgerOutboxStuck` (the oldest unpublished event has waited more than 2 minutes for 5
minutes). Every replica reports the age of the head of the queue, so this also catches a publisher
that hangs on to the relay lock: only one replica publishes at a time, and the others stand down
while it holds the lock. Find the session holding it:
```sql
SELECT a.pid, a.state, a.xact_start, a.client_addr
FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid
WHERE l.locktype = 'advisory' AND l.classid = 1279607879 AND l.objid = 1163022146 AND l.objsubid = 1;
```
A session that is `idle in transaction` with an old `xact_start` lost its client; PostgreSQL ends
it after a minute (`idle_in_transaction_session_timeout`). To end it at once:
`SELECT pg_terminate_backend(<pid>);`. Otherwise, follow the steps below.

1. Is Kafka reachable? Look for `Publishing outbox event ... failed; will retry` in the logs and
   check the broker's health.
2. See which row is stuck and why:
   ```sql
   SELECT id, event_type, attempts, last_error, created_at
   FROM outbox_events WHERE published_at IS NULL ORDER BY seq NULLS FIRST, created_at, id LIMIT 20;
   ```
3. How the relay handles failures:
   - **Broker unreachable:** the first send fails synchronously within `max.block.ms` (5 s) and
     stops the batch, so nothing is published until Kafka is back.
   - **Single aggregate failing:** an event failing on its own holds back only that aggregate's
     later events; everyone else keeps flowing.
   - **Poison event:** if `last_error` shows a permanent error (for example, message too large),
     that aggregate stays blocked until you fix the cause.

   Never delete unpublished rows.
4. Once Kafka recovers, the backlog drains on its own. One replica at a time publishes (an advisory
   lock keeps per-aggregate order), up to 10 batches of 100 events per run, and between runs it
   yields to the other jobs.

## Elevated 5xx

**Alert:** `LedgerHighErrorRate`. A 500 means an unexpected exception; business rejections are
4xx.

1. Take a `traceId` from a failing response, or from the `INTERNAL_ERROR` logs
   (`Unhandled exception` with a stack trace).
2. Check whether it is database pool exhaustion
   (`hikaricp_connections_pending > 0`, "Connection is not available"), which usually points to
   lock contention (next section).
3. Check whether it is a database error (`DataAccessException`), meaning Postgres is down, out of
   disk or failing over.

## Lock contention

**Alert:** `LedgerSlowRequests` (p99 > 500 ms). Requests that touch the same account queue on its
row lock (ADR-0002).

Waits are bounded:

- A statement waits at most `DB_LOCK_TIMEOUT` (3 s) for a row lock and runs for at most
  `DB_STATEMENT_TIMEOUT` (30 s).
- A request waits at most `DB_CONNECTION_TIMEOUT_MS` (5 s) for a pooled connection.

Past those limits the client gets `503 TEMPORARILY_UNAVAILABLE` with `Retry-After: 1`. The
transaction rolled back together with its idempotency key, so retrying with the same key is safe.
A rise in 503s is therefore the first symptom of contention.

1. Find the hot rows:
   ```sql
   SELECT l.relation::regclass, l.mode, a.pid, a.wait_event_type, now() - a.xact_start AS in_tx,
          left(a.query, 120)
   FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid
   WHERE NOT l.granted OR a.wait_event_type = 'Lock'
   ORDER BY in_tx DESC;
   ```
2. **Settlement account.** If the waits are on the settlement account, deposit or withdrawal
   volume exceeds what a single row can serialize. Short term, add replicas; the database is the
   bottleneck, but shorter queues help latency. Long term, shard settlement into sub-accounts
   (ADR-0002).
3. **One customer account.** A client is hammering a single customer account. Rate-limit that
   client at the gateway.
4. **Long transaction.** A long-running transaction holding a lock (the `in_tx` column) is the
   culprit. Terminate it only after identifying it: `SELECT pg_cancel_backend(<pid>);`

## Holds not expiring

**Symptom:** customers report funds still reserved after the hold deadline.

1. Look for `Expired N holds` in the logs every 5 s, and check that `LEDGER_JOBS_ENABLED` is not
   `false` everywhere.
2. List the overdue holds:
   ```sql
   SELECT count(*), min(expires_at) FROM holds WHERE status = 'ACTIVE' AND expires_at <= now();
   ```
3. If one hold keeps failing (an ERROR on each run), the sweeper's batch rolls back and expiry
   halts on purpose. A failed release means `held_amount` drifted, and reconciliation will show
   `HELD_EQUALS_ACTIVE_HOLDS`. Follow [Reconciliation mismatch](#reconciliation-mismatch).
4. Clients are never blocked by a late sweeper. After the deadline, capture and void already answer
   `HOLD_EXPIRED`; only available funds lag.

## Audit: who did what

Every transaction records who initiated it, and every hold records who authorized and who closed it
(ADR-0007). The value is the JWT subject; `system` means the service itself (hold expiry), and
`unknown` marks rows written before the audit trail existed.

- Everything one operator did in a time window (served by an index):
  ```sql
  SELECT id, type, currency, created_at FROM ledger_transactions
  WHERE initiated_by = '<subject>' AND created_at >= '<from>' AND created_at < '<to>'
  ORDER BY created_at;
  ```
- Who touched one account, newest first:
  ```sql
  SELECT t.created_at, t.type, p.amount, t.initiated_by, t.id
  FROM postings p JOIN ledger_transactions t ON t.id = p.transaction_id
  WHERE p.account_id = '<account id>'
  ORDER BY p.seq DESC LIMIT 50;
  ```
- The life of one hold: `SELECT status, authorized_by, closed_by, created_at, updated_at FROM holds
  WHERE id = '<hold id>';`

## Deploying

- Migrations run on startup (Flyway) and are forward-only. Never edit a released `V*.sql`; add a
  new one.
- Replicas can roll one at a time. All jobs are safe with several replicas: the relay takes an
  advisory lock, the sweeper uses `SKIP LOCKED`, reconciliation is claimed one run at a time, and
  the purges skip rows another replica is deleting.
- While a rollout from a version older than the advisory lock is in progress, old replicas still
  relay too, so per-aggregate event order is guaranteed again once the last old replica is gone.
- Shutdown is graceful (up to 20 s) so in-flight requests finish. Readiness turns DOWN first.
- Replicas' clocks must be synchronized (NTP, as Kubernetes nodes normally are): hold expiry,
  token expiry, idempotency retention and the reconciliation lease all use the replica's clock. A
  skew of seconds is harmless; minutes would shift when holds expire and when a silent
  reconciliation run is taken over.

### Releases with migrations

The first new replica migrates the schema while replicas of the previous version still serve
traffic, so every migration must work for both versions (`MigrationUpgradeIT` tests this).

- **Expand now, contract one release later.** A release only adds: nullable columns or columns
  with a default, new indexes, constraints. What the previous version still needs (defaults,
  compatibility triggers, old indexes) is removed by the *next* release, when no replica of the
  previous version is left.
- **No long locks.**
  - Indexes are built with `CREATE INDEX CONCURRENTLY`, each in its own migration file. Flyway
    runs such a file outside a transaction.
  - A constraint is added as `NOT VALID` and validated in a later migration.
  - DDL that takes a lock which blocks traffic touches one table per migration: while a migration
    waits for one table it must not already hold another.
  - Such a migration changes no rows; a backfill runs in a migration of its own.
  - Nothing rewrites a large table: no identity column, and no column with a volatile default.
- **Timeouts.** Flyway uses its own connection (`spring.flyway.*`), not the pool, so the request
  timeouts do not apply: an index build on a large table may take minutes.
  - A migration whose DDL takes a lock that blocks traffic (`ALTER TABLE`, `CREATE TRIGGER`)
    starts with `SET LOCAL lock_timeout`, 2 s by default (`FLYWAY_LOCK_TIMEOUT`). While it waits,
    requests on that table queue behind it; the timeout is below the requests' own 3 s
    (`DB_LOCK_TIMEOUT`), so they are delayed, never failed. Behind a long transaction it gives up,
    its transaction rolls back and the replica restarts and tries again. Keep it below
    `DB_LOCK_TIMEOUT`.
  - Index builds have no lock timeout. An index build waits for every older query in the database
    (a reconciliation scan, for example). It blocks no reads or writes while it waits, only
    vacuum, `ANALYZE` and other DDL on that table.
  - If a migration keeps giving up, a long transaction holds the table: find it in
    `pg_stat_activity` (a reconciliation run, for example) and let it finish or cancel it.
  - `MigrationRulesTest` enforces these rules on every migration after V2.
  - `FLYWAY_USER` / `FLYWAY_PASSWORD` can name a role that owns the schema while the application
    role only reads and writes rows.
- **Large tables.** Index builds and backfills grow with the table, and the replica running them
  must not be killed by its startup probe meanwhile. For large tables, run the migrations as a
  separate job before rolling the replicas, with the Flyway CLI and the same settings as the
  application, then start the replicas with `SPRING_FLYWAY_ENABLED=false`:
  ```bash
  flyway -url=jdbc:postgresql://... -user=... -locations=filesystem:src/main/resources/db/migration \
    -placeholders.ddlLockTimeout=2s -postgresql.transactional.lock=false \
    -initSql="SET client_connection_check_interval = '10s'; SET tcp_keepalives_idle = 30; SET tcp_keepalives_interval = 10; SET tcp_keepalives_count = 3; SET tcp_user_timeout = '60s'" \
    migrate
  ```
  V7 rewrites every closed hold in one statement: expect a burst of WAL and that table's closed
  rows to double in size until vacuum.
- **If an index migration fails** (a lock or connection error, for example), startup stops with
  "Detected failed migration", because a file that runs outside a transaction cannot roll back.
  Each of these files starts with `DROP INDEX CONCURRENTLY IF EXISTS`, so it is safe to run again:
  delete the failed row and restart.
  ```sql
  DELETE FROM flyway_schema_history WHERE success = false;
  ```
  A replica that is killed mid-build records nothing; the next start simply runs the file again.
  Its build is stopped too, within 10 s (`client_connection_check_interval` on Flyway's session),
  or within about a minute if its node or network vanished instead (TCP keepalive and
  `tcp_user_timeout`), so the retry never drops an index that was still being built.
- **Watch during the rollout:** 5xx rate on the old replicas, `pg_stat_activity` for sessions
  waiting on a lock, and `pg_stat_progress_create_index` for the index builds.

### Pending contract steps

To ship in the release *after* the one that introduced V3–V10, as new migrations:

```sql
-- no replica of the previous version writes without naming the author any more
ALTER TABLE ledger_transactions ALTER COLUMN initiated_by DROP DEFAULT;
ALTER TABLE holds ALTER COLUMN authorized_by DROP DEFAULT;
DROP TRIGGER holds_closed_by_previous_version ON holds;
DROP FUNCTION holds_closed_by_previous_version();
-- each in its own file: indexes only the previous version used
DROP INDEX CONCURRENTLY outbox_unpublished_idx;
DROP INDEX CONCURRENTLY accounts_owner_idx;
```
