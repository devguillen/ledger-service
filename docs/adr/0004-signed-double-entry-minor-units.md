# ADR-0004: Signed double-entry postings in integer minor units

- **Status:** Accepted
- **Date:** 2026-09-25

## Context

A ledger must never create or destroy money, and it must be auditable after the fact. Floating
point cannot represent most decimal amounts exactly. Mutable balance columns alone cannot explain
how a balance came to be.

## Decision

- **Amounts are `long` minor units.** Cents for BRL, USD and EUR. The API has no fractional
  amounts, and JSON input like `10.5` or `"100"` is rejected, not coerced.
- **Postings are signed.** Credit is `+` and debit is `−`. Every transaction has at least two
  postings, each account appears at most once, and **the postings sum to exactly zero**.
- **Customer accounts are platform liabilities.** Their balance and available funds
  (`balance − held`) are never negative.
- **System settlement accounts** represent money outside the platform (bank, payment rails). They
  normally carry a negative balance: a deposit of 100 debits settlement by 100 and credits the
  customer by 100.
- **Every account stores its balance and held amount.** Each posting stores `balance_after`, so a
  statement shows the running balance without recomputation.
- **History is immutable.** Transactions and postings are append-only, enforced by database
  triggers, including one against `TRUNCATE`. A mistake is corrected by a **reversal**: a new
  transaction that negates every posting of the original. A transaction can be reversed at most
  once (unique index), and reversals cannot be reversed.
- **All arithmetic uses `Math.addExact`.** An overflow is an error, not a wrap-around.

## Invariants (checked continuously by the reconciliation job)

| Id | Invariant |
|---|---|
| G1 | For every account, the balance equals the sum of its postings. |
| G2 | For every currency, the sum of all balances is zero. |
| G3 | For every customer, balance ≥ 0 and balance − held ≥ 0. |
| G4 | For every account, the held amount equals the sum of its active holds. |
| T1 | Every transaction sums to zero (also enforced at commit by a deferred trigger). |

## Consequences

- Money conservation (G2) can be proven at any time with one query. `LedgerInvariantsProperties`
  (jqwik) checks all invariants after every step of 1,000 random operation sequences per build.
- Signed postings are simpler than explicit debit/credit columns with "normal balance" per account
  type. The trade-off is that accountants may expect debit/credit notation in exports, which a
  reporting layer can derive.
- Currency exchange is out of scope. Accounts have one currency, and transactions are
  single-currency.
