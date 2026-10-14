# Ledger Service: Hardening Round Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the six defects found on 2026-10-14 by a fresh audit of the delivered service, make
three improvements, and leave the branch with zero known defects after an independent review.

**Architecture:** No new components. Each fix stays in the layer that owns the behavior:
migrations and Flyway settings, the build's dependency management, the reconciliation and purge
use cases with their adapters, one servlet filter at the web edge, and the JWT validator. The
contract work adds a customizer to the OpenAPI document and a conformance test that checks real
responses against `docs/openapi.json`.

**Tech Stack:** Java 25, Spring Boot 4.1.1 (Spring Security 7.1.1), PostgreSQL 17, Flyway 12.4,
springdoc 3.1.1 (OpenAPI 3.1), Testcontainers, Gradle 9.8, PIT 1.30.1 (gradle-pitest-plugin
1.19.0, pitest-junit5-plugin 1.2.3), Trivy 0.70.0, actionlint.

**Spec:** `docs/superpowers/specs/2026-09-25-ledger-service-design.md` (with its amendments). The
defects are the six items of the audit reported to the user on 2026-10-14; each is reproduced
below before it is fixed.

## Global Constraints

- Code in English; README in English and Portuguese, kept in parity.
- Hexagonal rules (ArchUnit): `domain` depends on the JDK only; `application` has no framework
  imports; adapters never depend on each other.
- Build: `./gradlew check` (spotless google-java-format, `-Werror`, JaCoCo line coverage ≥ 85 %).
- Migrations V1 and V2 are released and never edited. V3–V8 are unreleased (nothing was ever
  pushed or deployed) and may still change; the local compose database then has to be recreated.
- Every fix starts with a test that fails for the reported reason (TDD), and a mutation check
  where the test guards a one-line decision.

## Review Focus

1. The largest legitimate request (a 500-character description of escaped emoji, about 6 KB)
   must still pass the body limit — pinned in Task 5.
2. A migration that needs a strong lock while a long transaction holds a conflicting lock must
   give up within the lock timeout instead of queueing every request — pinned in Task 1.
3. A replica that never ran reconciliation or the relay must report "unknown", not a healthy 0 —
   pinned in Task 3.
4. Two replicas purging the same rows at the same time must neither fail nor double-count —
   pinned in Task 4.
5. Access tokens typed `at+jwt`, `application/at+jwt` or `JWT` in any letter case are accepted;
   other JOSE types (for example `dpop+jwt`, a DPoP proof) are rejected — pinned in Task 6.

---

### Task 1: Index builds wait; only strong-lock DDL has a lock timeout (defect 1)

The 5 s `lock_timeout` set for every migration connection also applies to
`CREATE INDEX CONCURRENTLY`, which waits for every older snapshot in the database. Verified: a
12 s query on an unrelated table made the index build fail after 5 s and left an invalid index.

**Files:**
- Modify: `src/main/resources/application.yml` (`spring.flyway`)
- Modify: `src/main/resources/db/migration/V3__outbox_sequence.sql`, `V5__audit_trail.sql`
- Create: `src/test/java/dev/guillen/ledger/persistence/MigrationRulesTest.java`
- Modify: `src/test/java/dev/guillen/ledger/persistence/MigrationUpgradeIT.java`
- Modify: `docs/runbook.md` (Releases with migrations)

**Interfaces:**
- Produces: Flyway placeholder `ddlLockTimeout` (`spring.flyway.placeholders.ddlLockTimeout`,
  env `FLYWAY_LOCK_TIMEOUT`, default `5s`).

- [ ] **Step 1: Failing tests.** `MigrationRulesTest` lints every `V*.sql` from V3 on:
  a file with `ALTER TABLE` or `CREATE TRIGGER` must start with
  `SET LOCAL lock_timeout = '${ddlLockTimeout}';`; a file with `CONCURRENTLY` must not set a
  lock timeout; `CREATE INDEX` without `CONCURRENTLY` is forbidden; `ADD CONSTRAINT … CHECK` or
  `FOREIGN KEY` must be `NOT VALID`. `MigrationUpgradeIT` extends `IntegrationTest` and migrates
  with the application's own Flyway configuration
  (`Flyway.configure().configuration(applicationFlyway.getConfiguration()).dataSource(scratch)`),
  and gains:
  - `indexBuildsWaitForLongQueriesInsteadOfFailingTheDeploy`: migrate to V2, start
    `SELECT pg_sleep(7)` on the scratch database in another thread, migrate to latest → success,
    every index valid;
  - `aMigrationThatNeedsAStrongLockGivesUpInsteadOfQueueingRequests`: an open transaction holds
    `ROW EXCLUSIVE` on `outbox_events` (uncommitted insert); migrating fails with a lock timeout;
    after the blocker rolls back, migrating succeeds;
  - `migrationsRunWithoutTheRequestTimeouts`: `SHOW statement_timeout` on the Flyway data
    source is `0`.
- [ ] **Step 2:** Run both test classes; expect the lint rule and the long-query test to fail
  (lock timeout after 5 s).
- [ ] **Step 3: Implement.** In `application.yml` replace `init-sqls` with
  `placeholders.ddlLockTimeout: ${FLYWAY_LOCK_TIMEOUT:5s}`; add as the first statement of V3 and
  V5: `SET LOCAL lock_timeout = '${ddlLockTimeout}';` (scoped to that migration's transaction).
- [ ] **Step 4:** Tests pass. Mutation check: drop the `SET LOCAL` from V3 → the strong-lock test
  hangs until the blocker is released and then fails its "gave up" assertion.
- [ ] **Step 5:** Runbook: index builds wait as long as needed (they block no one); migrations
  that take strong locks start with the `SET LOCAL`; the lint enforces it. Commit.

### Task 2: Vulnerable lz4-java (defect 2)

`at.yawk.lz4:lz4-java` 1.10.1 (transitive from `kafka-clients` 4.2.1) has CVE-2026-106451 (HIGH),
fixed in 1.11.4. Tomcat 11.0.27 is also out.

**Files:** Modify `build.gradle.kts`.

- [ ] **Step 1:** Trivy with a fresh database on the current image: exit 1, one HIGH (already
  observed on 2026-10-14).
- [ ] **Step 2:** `dependencyManagement { dependencies { dependency("at.yawk.lz4:lz4-java:1.11.4") } }`
  with the CVE in a comment; `extra["tomcat.version"] = "11.0.27"`.
- [ ] **Step 3:** `dependencyInsight` shows 1.11.4 and 11.0.27; `OutboxRelayIT` passes.
- [ ] **Step 4:** Rebuild the image; Trivy exit 0. Commit.

### Task 3: Reconciliation and relay cannot fail silently (defect 3)

`ledger.reconciliation.mismatches` starts at 0 and keeps its last value when the job fails; the
full-scan queries run under the 30 s request statement timeout, so on a large ledger every run
fails and no alert fires.

**Files:**
- Modify: `application/port/LedgerMetrics.java`, `application/reconciliation/ReconciliationService.java`
- Modify: `adapters/out/metrics/MicrometerLedgerMetrics.java`
- Modify: `adapters/out/persistence/JdbcReconciliationQueries.java`
- Modify: `ops/prometheus/alerts.yml`, `ops/grafana/dashboards/ledger.json`, `docs/runbook.md`
- Test: `adapters/out/metrics/MicrometerLedgerMetricsTest.java` (new),
  `application/reconciliation/ReconciliationServiceTest.java` (new), `ReconciliationIT.java`

**Interfaces:**
- Produces: `LedgerMetrics.reconciliationCompleted(int mismatches, Instant completedAt)`
  (replaces `reconciliationMismatches(int)`); gauge `ledger.reconciliation.completed.timestamp`
  (seconds, 0 = never); property `ledger.jobs.reconciliation-timeout` (default `10m`).

- [ ] **Step 1: Failing tests.** `MicrometerLedgerMetricsTest`: before any run the mismatches
  gauge is NaN and the timestamp 0; after `reconciliationCompleted(2, t)` they are 2 and
  `t.getEpochSecond()`. `ReconciliationServiceTest` (fakes): a run whose query throws records no
  completion; a clean run records 0 at the clock's time. `ReconciliationIT`:
  `reconciliationQueriesRunUnderTheJobTimeoutNotTheRequestTimeout` builds
  `JdbcReconciliationQueries` with a 1 ms timeout (the balance check is cancelled) and with 10 s
  (it passes).
- [ ] **Step 2:** Run; expect NaN assertion and compile failures.
- [ ] **Step 3: Implement.** Mismatches held in an `AtomicLong` with `-1` = never (NaN); the
  timestamp in another `AtomicLong`. `ReconciliationService` calls `reconciliationCompleted`
  after all four checks. `JdbcReconciliationQueries` runs each check in a read-only transaction
  that first executes `SELECT set_config('statement_timeout', :ms, true)`.
- [ ] **Step 4:** Alert `LedgerReconciliationStalled`:
  `time() - max(ledger_reconciliation_completed_timestamp_seconds) > 1800 or absent(...)`,
  for 5m. Grafana: stat panels "Reconciliation: last run (age)" and "Outbox relay: last run
  (age)". Runbook section. `promtool check rules` passes; the exported metric names are checked
  against a live scrape.
- [ ] **Step 5:** Tests pass; full check; commit.

### Task 4: Purges in batches (defect 4)

Both purges are a single `DELETE`. After any pause the backlog no longer fits in the statement
timeout, every run fails, and the tables grow forever.

**Files:**
- Modify: `application/port/IdempotencyRepository.java`, `adapters/out/persistence/JdbcIdempotencyRepository.java`
- Modify: `application/housekeeping/HousekeepingService.java`, `config/ApplicationConfig.java`
- Modify: `adapters/out/outbox/OutboxHousekeeping.java`
- Test: `application/housekeeping/HousekeepingServiceTest.java` (new),
  `persistence/JdbcIdempotencyRepositoryIT.java`, `adapters/out/outbox/OutboxRelayIT.java`

**Interfaces:**
- Produces: `IdempotencyRepository.deleteCreatedBefore(Instant cutoff, int limit)` (oldest first,
  at most `limit` rows); `OutboxHousekeeping.purgeBatch(Instant cutoff, int limit)`; property
  `ledger.jobs.purge-batch-size` (default 10000).

- [ ] **Step 1: Failing tests.** Repository: three old keys, limit 2 → the two oldest go, the
  third stays. Service (fake repository, batch 2, five old rows) → returns 5 after three calls.
  Outbox: five old published events, batch 2 → `purgeBatch` deletes 2; `purgePublishedBefore`
  deletes all five. Concurrency: two threads purging the same old rows → no exception, total
  deleted equals the rows.
- [ ] **Step 2:** Run; compile failures.
- [ ] **Step 3: Implement.**
  ```sql
  DELETE FROM idempotency_keys k
  USING (SELECT caller_id, idempotency_key FROM idempotency_keys
         WHERE created_at < :cutoff ORDER BY created_at LIMIT :limit) old
  WHERE k.caller_id = old.caller_id AND k.idempotency_key = old.idempotency_key
  ```
  ```sql
  DELETE FROM outbox_events WHERE id IN (
    SELECT id FROM outbox_events WHERE published_at < :cutoff ORDER BY published_at LIMIT :limit)
  ```
  Loops: repeat while a batch comes back full.
- [ ] **Step 4:** Tests pass; commit.

### Task 5: Request body limit (defect 5)

A customer token can send any body size; a 15 MB body was read and parsed before being refused.

**Files:**
- Create: `adapters/in/web/RequestBodyLimit.java` (filter + limited request wrapper),
  `adapters/in/web/ContentTooLargeException.java`
- Modify: `adapters/in/web/ApiExceptionHandler.java`, `adapters/in/web/OpenApiConfig.java`,
  `src/main/resources/application.yml`
- Test: `api/RequestBodyLimitApiIT.java` (new)

**Interfaces:**
- Produces: property `ledger.http.max-request-body` (`DataSize`, default `64KB`); problem code
  `CONTENT_TOO_LARGE` (413, web-level like `UNAUTHENTICATED`).

- [ ] **Step 1: Failing tests.** A transfer padded with whitespace to 64 KB + 1 byte → 413
  `CONTENT_TOO_LARGE` with a `traceId`, and no money moved; the same padded to exactly 64 KB →
  201; a chunked upload (no `Content-Length`) over the limit → 413; the largest legitimate
  request (500 escaped emoji, ~6 KB) → 201.
- [ ] **Step 2:** Run; the oversize cases currently answer 201.
- [ ] **Step 3: Implement.** Filter ordered `Ordered.HIGHEST_PRECEDENCE + 100` (after the
  observation filter, so the trace id exists; before Spring Security): reject a declared length
  above the limit at once through `ProblemResponseWriter`; otherwise wrap the request so reading
  past the limit throws `ContentTooLargeException` (an `IOException`), which the handler maps to
  413 wherever it appears in the cause chain. Document 413 on every POST in the contract.
- [ ] **Step 4:** Tests pass; regenerate `docs/openapi.json`; commit.

### Task 6: Accept RFC 9068 access tokens (defect 6)

Spring Security 7.1's default validators accept only `typ: JWT`; identity providers that issue
RFC 9068 tokens (`at+jwt`) would be locked out. The decoder itself does not check `typ`
(verified: `NO_TYPE_VERIFIER` by default).

**Files:** Modify `adapters/in/web/JwtValidation.java`, `support/TestJwts.java`; tests
`JwtValidationTest.java`, `SecurityApiIT.java`.

- [ ] **Step 1: Failing tests.** IT: a token with `typ: at+jwt` → 200; `dpop+jwt` → 401. Unit:
  `JWT`, `at+jwt`, `application/at+jwt`, `AT+JWT` and no `typ` accepted; `dpop+jwt` rejected.
- [ ] **Step 2:** Run; `at+jwt` is 401.
- [ ] **Step 3: Implement.** `JwtValidators.createDefaultWithValidators(List.of(issuer,
  type, audience, subject))` with `type = new JwtTypeValidator("JWT", "at+jwt",
  "application/at+jwt")`, `setAllowEmpty(true)` (Spring keeps its timestamp and certificate
  checks and adds its own type check only when none is given).
- [ ] **Step 4:** Tests pass; commit.

### Task 7: Response fields declared required or nullable, and a conformance test

**Files:**
- Modify: response DTOs in `adapters/in/web/dto` (`@org.jspecify.annotations.Nullable` on the
  components that can be null), `adapters/in/web/OpenApiConfig.java`
- Create: `src/test/java/dev/guillen/ledger/api/ContractConformanceIT.java`,
  `src/test/java/dev/guillen/ledger/support/Contract.java`

- [ ] **Step 1: Failing test.** `Contract` loads `docs/openapi.json` and checks a response: its
  status is documented for that operation, its content type matches, and its body conforms to the
  schema (required present, no undocumented properties, `null` only where the type allows it,
  types match). `ContractConformanceIT` drives representative flows (accounts, statements, every
  transaction type as operator and customer, a reversal, holds in every state, problem responses
  400/404/409/422/413).
- [ ] **Step 2:** Run; nullable fields that are `null` violate `type: string`.
- [ ] **Step 3: Implement.** An `OpenApiCustomizer` reads each `*Response` record: components
  without `@Nullable` are `required`; nullable ones get `"null"` added to their type. The `Problem`
  schema lists its required fields. Regenerate the contract.
- [ ] **Step 4:** Tests pass; commit.

### Task 8: Pin CI actions and base images

**Files:** `.github/workflows/ci.yml`, `.github/workflows/codeql.yml`, `Dockerfile`, README.

- [ ] **Step 1:** Every `uses:` pinned to the commit of its current release, with the exact
  version in a comment (resolved with `git ls-remote`); every `FROM` pinned to the current
  multi-arch index digest. Dependabot (already configured for both ecosystems) keeps them current.
- [ ] **Step 2:** `actionlint` passes on both workflows; the image builds; Trivy clean. Commit.

### Task 9: Mutation testing of the domain

**Files:** `build.gradle.kts`, `.github/workflows/ci.yml`, README; tests for surviving mutants.

- [ ] **Step 1:** Apply `info.solidsoft.pitest` 1.19.0 (PIT 1.30.1, JUnit 5 plugin 1.2.3) to
  `dev.guillen.ledger.domain.*` with its unit tests; run it.
- [ ] **Step 2:** For each surviving mutant, add the missing test, or record why it is equivalent.
- [ ] **Step 3:** Set `mutationThreshold` to the reached score; CI runs `./gradlew pitest`.
  Commit.

### Task 10: Documentation, review round 4, verification

- [ ] README (EN/PT), spec (413, reconciliation timeout, purge batches, accepted token types),
  runbook; link check.
- [ ] Independent review (opus, read-only) of `ef02213..HEAD`: the review-3 fixes were never
  reviewed independently, plus this round. Fix every Critical and Important finding with TDD.
- [ ] Verification: fresh clone `./gradlew clean check` and `pitest`; compose database recreated;
  rolling upgrade again (previous version under load while V3–V8 apply); demo; k6 100/s; Trivy
  with a fresh database; actionlint; promtool.
