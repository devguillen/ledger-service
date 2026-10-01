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

**Alert:** `LedgerReconciliationMismatch` (`ledger_reconciliation_mismatches > 0`). **Severity:
critical.** Money state disagrees with the journal.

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
5. The next reconciliation run (every 5 minutes) clears the gauge. Write an incident report: how
   did a balance change without a posting?

## Outbox backlog

**Alert:** `LedgerOutboxBacklog` (`ledger_outbox_pending > 1000` for 5 minutes). Consumers are
not receiving events. No money is at risk, because events are durable in Postgres.

1. Is Kafka reachable? Look for `Publishing outbox event ... failed; will retry` in the logs and
   check the broker's health.
2. See which row is stuck and why:
   ```sql
   SELECT id, event_type, attempts, last_error, created_at
   FROM outbox_events WHERE published_at IS NULL ORDER BY seq LIMIT 20;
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
  advisory lock, the sweeper uses `SKIP LOCKED`, and the others are read-only or idempotent.
- Shutdown is graceful (up to 20 s) so in-flight requests finish. Readiness turns DOWN first.
