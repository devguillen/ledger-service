# ADR-0007: Record who moved the money

- **Status:** Accepted
- **Date:** 2026-09-30

## Context

A ledger has to answer "who did this?" for every movement, for incident investigations, fraud
analysis and regulators alike. The ledger already recorded what moved and when, but not who asked
for it. The idempotency table does store the caller, but it is purged after its retention period and
it never covers the holds that the sweeper closes.

The answer has to be as durable as the money itself. It cannot be optional either: a field that some
code path forgets to fill is worse than no field at all, because it looks trustworthy.

## Decision

- **Transactions.** Every `ledger_transactions` row records `initiated_by`, the JWT subject of the
  caller. That is the customer for withdrawals and transfers, and the operator for deposits,
  reversals and hold captures. A reversal belongs to whoever reversed, not to the author of the
  original.
- **Holds.** Every hold records `authorized_by`, plus `closed_by` for whoever captured or voided it.
  An expiry is recorded as `system`. A CHECK keeps `closed_by` set exactly when the hold is no longer
  active.
- **Mandatory by construction.** The domain carries an `Actor` value. Every transaction factory and
  every hold transition requires one, and the constructors reject a missing one, so no code path
  can create a transaction without an author.
- **`system` is reserved.** `JwtValidation` rejects tokens whose subject is `system`, so `system` in
  the trail always means the service itself, never a caller.
- **Events carry the actor:** `TransactionPosted.initiatedBy`, `HoldAuthorized.authorizedBy`,
  `HoldCaptured.capturedBy` and `HoldVoided.voidedBy`. `HoldExpired` has no actor field, because an
  expiry is always the system. These are additive fields, so `schemaVersion` stays at 1 (see
  [events](../events.md)).
- **API.** Operators see `initiatedBy` on transactions, and `authorizedBy` / `closedBy` on holds
  (an operator-only resource). Customers never see `initiatedBy`. It would reveal which operator
  acted on their account, and the identity of whoever sent them money.
- **Old rows** carry `unknown`: those written before migration `V5__audit_trail.sql`, and those
  written by a replica of the previous version while a rolling deploy is in progress. `unknown` is
  reserved like `system`, so no caller can claim it.
- **Rollout.** The migration is the expand step of an expand/contract pair. The new columns keep
  a default of `unknown`, and a trigger fills `closed_by` for holds that the previous version
  closes, so replicas of both versions can write during the deploy. The next release removes the
  defaults and the trigger (see the [runbook](../runbook.md#pending-contract-steps)); from then on
  the database itself refuses a row without an author.

Account opening needs nothing new: customers can only open accounts for themselves, so
`accounts.owner_id` already records who opened each one.

## Consequences

- The author of a transaction can never be rewritten, because `ledger_transactions` is append-only.
  `closed_by` is written once, at the transition, under the hold's row lock.
- Audit questions are plain SQL. An index on `(initiated_by, created_at)` serves "everything this
  operator did between T1 and T2" (see the [runbook](../runbook.md#audit-who-did-what)).
- The subject is an opaque identifier from the identity provider, and mapping it to a person is the
  provider's job. The ledger stores no names or e-mail addresses (data minimization).
- The trail records the authenticated principal. It does not record the source IP or the user
  agent: those belong to access logs at the gateway, which can be correlated through the trace id
  returned in every response.
- Every service method that changes money takes the `Caller`, and the tests carry an actor fixture.
