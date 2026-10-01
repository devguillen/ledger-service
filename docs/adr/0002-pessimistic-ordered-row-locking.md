# ADR-0002: Pessimistic row locks acquired in a fixed order

- **Status:** Accepted
- **Date:** 2026-09-25

## Context

Balances are read, checked ("enough available funds?") and written back. Under concurrency this
is the classic lost-update and double-spend problem. We considered three options:

1. **Optimistic concurrency** with a version column and retries. This is cheap when contention is
   low, but it degrades into retry storms on hot accounts, exactly where a ledger most needs to
   behave well.
2. **Single-writer per account** (partitioned log or event sourcing). This has the best
   throughput, but API responses become eventually consistent and the system is several times
   more complex.
3. **Pessimistic row locks** held for one short database transaction.

## Decision

Option 3. Every mutating use case runs in one PostgreSQL transaction (READ COMMITTED) and locks the
rows it will touch before reading their state:

```sql
SELECT ... FROM accounts WHERE id IN (...) ORDER BY id FOR NO KEY UPDATE
```

- Locks are always taken in ascending id order, so two transactions can never wait on each other
  in a cycle.
- `FOR NO KEY UPDATE` is the precise mode:
  - Writers still exclude each other.
  - It does not conflict with the `FOR KEY SHARE` locks that foreign-key checks take when a row
    merely *references* an account, such as a new hold pointing at a merchant.
  - That is why authorizing a hold locks only the source account. The destination is read, because
    its type and currency never change, so a busy merchant account never delays authorizations.
- When a hold is involved, the hold row is locked first, then its accounts. No path locks accounts
  and then a hold.
- The expiry sweeper claims due holds with `FOR UPDATE SKIP LOCKED`. It never waits on a hold that
  a capture or void is processing.

Checks run against the locked, current rows. Balances, postings, the hold, the outbox event and
the idempotency key all commit together.

Several layers enforce the invariants:

- The domain validates every leg before applying any of them.
- The database rejects unbalanced or cross-currency transactions at commit, using a deferred
  constraint trigger.
- The database rejects negative customer funds with a `CHECK`.
- The postings and transactions tables are append-only, enforced by triggers.

## Consequences

- Correctness is simple to argue and is tested. `ConcurrencyIT` runs 32 threads against the real
  API: double spends, opposing transfers, and racing captures, voids and sweeps. Removing the
  `ORDER BY` makes the deadlock test fail with Postgres "deadlock detected". Removing the
  `FOR NO KEY UPDATE` makes the lock test fail, and changing it back to `FOR UPDATE` makes
  `HoldsApiIT.authorizingNeverWaitsForWritersOfTheMerchantAccount` fail, because the hold's
  foreign-key check then has to wait for the writer. All three checks were run as mutations.
- **Hot accounts serialize.** Every deposit and withdrawal touches the currency's settlement
  account, so their throughput is bounded by one row lock (see `docs/load-test.md`). The known
  scale-out path is to split each settlement account into N sub-accounts, pick one per request
  (for example, hash of the idempotency key), and reconcile the sum. Customer-to-customer
  transfers, the dominant traffic, do not touch settlement.
- Lock waits hold a pooled connection. The pool size and a lock timeout are the levers for
  back-pressure (see the runbook).
- Per account, postings are inserted only while the account row is locked. So posting `seq` order
  equals commit order for that account, which is what makes keyset pagination of statements
  gap-free.
