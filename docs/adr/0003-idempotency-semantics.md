# ADR-0003: Idempotency keys claimed inside the business transaction

- **Status:** Accepted
- **Date:** 2026-09-25

## Context

Clients of a money API retry: timeouts, network drops, crashing mobile apps. A retried transfer
must never move money twice, and a key accidentally reused for a different request must not
silently return the wrong result.

## Decision

- Every `POST` requires an `Idempotency-Key` header of 1–255 printable ASCII characters. Keys are
  scoped per caller (JWT `sub`), so two customers cannot collide.
- The web layer computes a **fingerprint**: SHA-256 of the method, the path and the canonical JSON
  of the parsed body. A different path or body with the same key is a different request.
- The service claims the key with `INSERT ... ON CONFLICT DO NOTHING` as the **first statement of
  the business transaction**.
  - **Claimed:** run the operation and record the created resource on the key row. Both commit
    atomically.
  - **Already committed, same fingerprint:** return the stored resource with the endpoint's
    success status and `Idempotent-Replayed: true`.
  - **Different fingerprint:** `422 IDEMPOTENCY_KEY_REUSED`.
  - **In flight in another transaction:** Postgres blocks the insert until that transaction ends,
    so concurrent duplicates serialize. `ConcurrencyIT` fires 30 identical requests at once and
    sees exactly one effect.
- **Only successes are recorded.** A rejected request (for example `INSUFFICIENT_FUNDS`) rolls back
  together with its key. It had no effect, so a retry with the same key is evaluated afresh and
  may succeed once funds arrive. This is a deliberate difference from Stripe, which also caches
  4xx results.
- A replay returns the **current** representation of the resource. A transaction's postings never
  change, but `reversedByTransactionId` appears once it has been reversed. A hold reflects its later
  transitions (captured, voided or expired).
- Keys are purged after 24 hours by a scheduled job, in bounded batches so that a backlog always
  drains. Later retries count as new requests.

## Consequences

- There is no separate lock service or cache, and no window between "remember the key" and "do the
  work".
- Clients must generate a fresh key per logical operation and reuse it only for retries of that
  same operation. The OpenAPI document says so.
- Because failures are not cached, a client that retries a declined payment forever may eventually
  succeed. That is the desired behavior for insufficient funds, and harmless for validation
  errors.
