# Ledger Service: Polish Round Implementation Plan

> **Status:** completed, including review round 3 and its fixes (migrations reworked as expand-only V3–V8, single-publisher relay); see the git history.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this
> plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Close every open item from code reviews 1–2 and the remaining big-tech gaps, so that the
branch has no known deferred issue.

**Architecture:** Unchanged: a hexagonal modular monolith. This round:
- adds an audit trail (who initiated what) to the domain;
- tightens edges (validation, JWT, routes, error messages);
- makes the outbox ordering deterministic;
- decouples observability from the connection pool;
- versions the API contract.

**Tech stack:** as in `2026-09-25-ledger-service.md`.

**Spec:** `docs/superpowers/specs/2026-09-25-ledger-service-design.md` (it gets amended as each task
lands).

## Global Constraints

- Every behavior change starts with a failing test (TDD).
- Configuration-only changes need evidence in a real run.
- Every commit leaves `./gradlew check` green.
- Migrations are forward-only: new `V3+` files. Released `V1`/`V2` are never edited.
- The domain imports only `java.*`. The application layer imports only the JDK and the domain
  (SLF4J is removed in Task 1).
- Commit messages follow Conventional Commits and end with the Co-Authored-By trailer.

## Review Focus

1. A replayed request returns a body byte-for-byte equal to the original response.
2. Events of one hold are published in creation order even within the same millisecond.
3. A token minted for another audience, or without a usable subject, is rejected with 401.
4. Authorizing a hold never waits on locks held on the destination (merchant) account.
5. Metrics stay scrapeable while the connection pool is exhausted.

---

### Task 1: Application layer free of logging; guard the posting engine

**Files:** `ArchitectureTest`, `ReconciliationService`, `LedgerJobs`

- [x] **RED:** remove `org.slf4j..` from the application rule, and add the rule "only `Ledger`
  calls `Account.applyPosting`". Run `ArchitectureTest`. It fails on `ReconciliationService`.
- [x] **GREEN:** `ReconciliationService` returns the report without logging. `LedgerJobs` logs
  every mismatch at ERROR.
- [x] Commit.

### Task 2: Neutral business error messages

**Files:** `LedgerTransaction`, `Hold`, `Ledger`, `MovementsApiIT`

- [x] **RED:** a transfer into another customer's USD account must not echo `USD` or that
  account's id in `detail`.
- [x] **GREEN:** the currency-mismatch messages name only the request currency.
- [x] Commit.

### Task 3: Unknown routes answer 404 to authorized callers

**Files:** `SecurityConfig`, `InputValidationApiIT`

- [x] **RED:** an authenticated `GET /nothing-here` expects `404 NOT_FOUND`. An anonymous one still
  gets 401.
- [x] **GREEN:** `anyRequest().hasAnyAuthority(WALLET, OPERATOR)` replaces `denyAll()`.
- [x] Commit.

### Task 4: Free text validated at the edge; replays equal originals

**Files:** `dto/FreeText`, DTOs, `LedgerTransaction`, `InputValidationApiIT`, `MovementsApiIT`,
`AccountsApiIT`, `HoldsApiIT`

- [x] **RED:**
  - an unpaired surrogate (`\ud800`) in `description` must give 400;
  - control characters must give a field error on `description`;
  - the replay body must equal the fresh body for a transfer, an account and a hold capture.
- [x] **GREEN:**
  - `@Pattern(FreeText.PATTERN)` on `description` and `reason`;
  - the domain also rejects unpaired surrogates.
- [x] Commit.

### Task 5: JWT validation owned by the service (audience by default)

**Files:** `JwtValidation` (production validators), `SecurityConfig` (explicit `JwtDecoder`),
`TestSecurityConfig`, `TestJwts`, `SecurityApiIT`, `application.yml`, `docker-compose.yml`

- [x] **RED:** a token for another audience must give 401. The test decoder must use the production
  validator factory.
- [x] **GREEN:**
  - `JwtValidation.validator(issuer, audiences)` covers timestamps, issuer, audience and subject;
  - the production decoder is built from the standard `spring.security.oauth2.resourceserver.jwt.*`
    properties;
  - `audiences` defaults to `ledger-service`.
- [x] Commit.

### Task 6: Lock precision (`FOR NO KEY UPDATE`); authorize without locking the destination

**Files:** `JdbcAccountRepository`, `HoldService`, `HoldsApiIT`, ADR-0002

- [x] **RED:** while another transaction holds `FOR NO KEY UPDATE` on the merchant account, an
  authorization must succeed (it currently waits for the lock timeout and returns 503).
- [x] **GREEN:**
  - `lockAll` switches to `FOR NO KEY UPDATE`;
  - `authorize` locks only the source account and reads the destination (immutable fields);
  - the FK `KEY SHARE` does not conflict with `NO KEY UPDATE`.
- [x] Commit.

### Task 7: Deterministic outbox order and a versioned envelope

**Files:** `V4__outbox_sequence.sql`, `OutboxRelay`, `OutboxRelayIT`, ADR-0005

- [x] **RED:**
  - two events of one aggregate with the same `created_at`, whose ids sort in reverse, must be sent
    in insertion order;
  - the envelope must carry `schemaVersion: 1`.
- [x] **GREEN:**
  - add an identity column `seq` and claim `ORDER BY seq`;
  - add `schemaVersion` to the envelope.
- [x] Commit.

### Task 8: Outbox backlog gauge independent of the pool

**Files:** `OutboxBacklog`, `OutboxRelay`, `OperationalEndpointsIT`

- [x] **RED:** with every pooled connection checked out, `/actuator/prometheus` must answer within
  2 s and include `ledger_outbox_pending`.
- [x] **GREEN:** the gauge reads a counter that the relay refreshes after each run.
- [x] Commit.

### Task 9: Audit trail

**Files:**
- `V3__audit_trail.sql`
- `domain/Actor`
- `LedgerTransaction` (`initiatedBy`); `Hold` (`authorizedBy`, `closedBy`)
- the services: they now take a `Caller`
- the repositories; the events (`initiatedBy`, `authorizedBy`, `closedBy`)
- the responses: `initiatedBy` for operators only
- ADR-0007

- [x] **RED:**
  - a deposit records the operator;
  - a transfer records the customer;
  - a reversal records the operator;
  - capture and void record the closer; expiry records `system`;
  - events carry the actor;
  - a customer never sees `initiatedBy`.
- [x] **GREEN:** implement the above. Rows written before this migration read `unknown`.
- [x] Commit.

### Task 10: Paginated account listing

**Files:** `AccountService`, `AccountRepository`, `AccountController`, `AccountsApiIT`

- [x] **RED:** with 3 accounts and `limit=2`, the listing returns pages of 2 and 1 in creation
  order, and a garbage cursor gives 400.
- [x] **GREEN:** keyset pagination on the account id (UUIDv7, time-ordered).
- [x] Commit.

### Task 11: Versioned API contract

**Files:** `docs/openapi.json`, `OpenApiContractIT`

- [x] **RED:** the test compares the canonicalized `/v3/api-docs` with `docs/openapi.json`. The file
  is missing, so it fails.
- [x] **GREEN:** generate the file with `UPDATE_OPENAPI=true` and commit it.
- [x] Commit.

### Task 12: Supply chain and load-test strictness

**Files:** `.github/workflows/ci.yml` (Trivy image scan), `k6/transfer-load.js` (201 only)

- [x] Run Trivy locally against the image. The k6 run at 100/s must pass with 201-only checks.
- [x] Commit.

### Task 13: Documentation

**Files:**
- `docs/events.md`
- `docs/adr/0007-audit-trail.md`
- ADR-0002, ADR-0003 and ADR-0005 amendments
- README (EN/PT parity: layout, problem example, 503, pagination)
- runbook (audit queries)
- spec amendments
- architecture (data model)

- [x] Link check.
- [x] Commit.

### Task 14: Review round 3 and verification

- [x] An independent reviewer covers the polish range.
- [x] Fix every Critical and Important finding, each with TDD.
- [x] Verify with a fresh clone running `./gradlew clean check`, a compose rebuild with the demo,
  and a k6 run.
