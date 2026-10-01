# Ledger Service Implementation Plan

> **Status:** completed. Every task below was implemented, reviewed twice and verified; see the git history.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a production-grade digital wallet on a double-entry ledger: correct
under concurrency, idempotent, auditable, observable, documented.

**Architecture:** A hexagonal modular monolith in one Spring Boot service. The
domain is pure Java. Application use cases sit behind ports. Adapters cover web,
JDBC persistence, the outbox/Kafka path, metrics, and scheduling. Every mutation
runs in one Postgres transaction and locks accounts with `FOR UPDATE` in ascending
id order.

**Tech Stack:** Java 25, Spring Boot 4.1.1, Gradle 9.8 (Kotlin DSL), PostgreSQL
17, Flyway, Spring JDBC `JdbcClient`, Apache Kafka (KRaft), Spring Security
OAuth2 Resource Server, springdoc-openapi 3.1.1, Micrometer/Prometheus,
OpenTelemetry, JUnit 6, AssertJ, Testcontainers 2.0.5, jqwik 1.10.1, ArchUnit
1.5.0, Spotless 8.10.2, JaCoCo, k6.

**Spec:** `docs/superpowers/specs/2026-09-25-ledger-service-design.md`

**Execution mode:** Native. The plan's author implements every task inside the
session that wrote the spec. This plan fixes files, interfaces, SQL, and test
cases. For routine glue code, it gives exact signatures and behavior instead of
full listings. Independent code reviews run twice: after Task 13, and after
Task 20 (whole branch plus security review).

## Global Constraints

- Base package `dev.guillen.ledger`. Code, commits, and docs are in English. The
  README is bilingual (`README.md` + `README.pt-BR.md`).
- Money is a `long` in minor units, never floating point. Per-operation amounts
  run from 1 to `1_000_000_000_000`.
- Supported currencies: `BRL`, `USD`, `EUR`. Each has a seeded settlement
  account.
- Every mutating use case runs in exactly one DB transaction. Accounts are locked
  with `SELECT … ORDER BY id FOR UPDATE`. Holds are always locked before accounts.
- `domain` imports only `java.*`. `application` imports only `java.*`,
  `org.slf4j.*`, and the domain. No adapter depends on another adapter.
- Every `POST` requires an `Idempotency-Key` of 1–255 printable ASCII
  characters (0x21–0x7E).
- Errors are RFC 9457 `application/problem+json` with `code` and `traceId`
  extensions. A 500 never leaks exception details.
- `./gradlew check` must pass: Spotless, tests, ArchUnit, and JaCoCo (line
  coverage ≥ 0.85).
- Commit messages follow Conventional Commits.

## Review Focus

1. **Concurrent capture / void / expiry of the same hold.** Exactly one
   transition wins, and `held_amount` stays equal to the sum of active holds.
   Test: Task 13.
2. **One `Idempotency-Key` reused on a different endpoint with an identical
   body.** Expect `422 IDEMPOTENCY_KEY_REUSED`, because the fingerprint includes
   method and path. Test: Task 10.
3. **Malformed input.** Non-UUID path ids, broken JSON, amount `10.5` or `"100"`,
   zero, negative, above the cap, lowercase `brl`. Expect `400`/`422` problem
   responses, never `500`. Test: Task 10.
4. **Statement pagination.** A tampered or garbage cursor returns
   `400 VALIDATION_FAILED`. Paging while new postings arrive yields no
   duplicates or gaps among older entries. Test: Task 10.
5. **Token edge cases.** An expired token, a wrong issuer, or a bad signature
   returns `401`; a missing scope returns `403`. Both bodies are problem+json.
   Test: Task 9.

---

## File Structure

```
settings.gradle.kts, build.gradle.kts, gradle/wrapper/*, gradlew, gradlew.bat
.gitignore, .gitattributes, .editorconfig
src/main/java/dev/guillen/ledger/
  LedgerApplication.java
  domain/
    CurrencyCode.java            enum BRL/USD/EUR + parse + settlementAccountId()
    Money.java                   record(long amount, CurrencyCode currency), positive, capped
    ErrorCode.java               enum of business error codes
    LedgerException.java         RuntimeException carrying ErrorCode
    UuidV7.java                  pure UUIDv7 construction
    account/AccountId.java, AccountType.java, Account.java
    transaction/TransactionId.java, TransactionType.java, Posting.java,
               LedgerTransaction.java, Entry.java, Ledger.java
    hold/HoldId.java, HoldStatus.java, Hold.java
    event/DomainEvent.java (sealed), AccountOpened.java, TransactionPosted.java,
          HoldAuthorized.java, HoldCaptured.java, HoldVoided.java, HoldExpired.java
  application/
    Caller.java                  record(String subject, boolean operator)
    AccessPolicy.java            ownership checks → ACCOUNT_NOT_FOUND / TRANSACTION_NOT_FOUND
    port/AccountRepository.java, TransactionRepository.java, HoldRepository.java,
         IdempotencyRepository.java, DomainEventOutbox.java, IdGenerator.java,
         TransactionRunner.java, LedgerMetrics.java, ReconciliationQueries.java
    idempotency/IdempotencyRequest.java, IdempotentResult.java, ResourceType.java,
                IdempotencyRecord.java, IdempotencyService.java
    account/AccountService.java, StatementEntry.java, StatementPage.java
    movement/MovementService.java          deposit / withdraw / transfer
    transaction/TransactionService.java, TransactionDetails.java   get / reverse
    posting/PostingService.java            lock-free core: apply + persist + event + metric
    hold/HoldService.java                  authorize / capture / void / get / expireDue
    reconciliation/Mismatch.java, ReconciliationReport.java, ReconciliationService.java
    housekeeping/HousekeepingService.java  purge idempotency keys
  adapters/in/web/
    SecurityConfig.java, ProblemAuthenticationEntryPoint.java, ProblemAccessDeniedHandler.java
    Callers.java, IdempotencyHeaders.java, RequestFingerprint.java, StatementCursor.java
    ApiExceptionHandler.java, ErrorStatus.java, OpenApiConfig.java
    AccountController.java, MovementController.java, TransactionController.java, HoldController.java
    dto/*.java                   request/response records
  adapters/in/scheduling/LedgerJobs.java
  adapters/out/persistence/
    JdbcAccountRepository.java, JdbcTransactionRepository.java, JdbcHoldRepository.java,
    JdbcIdempotencyRepository.java, JdbcReconciliationQueries.java, SpringTransactionRunner.java
  adapters/out/outbox/
    JdbcDomainEventOutbox.java, OutboxRelay.java, EventEnvelope.java, OutboxHousekeeping.java
  adapters/out/metrics/MicrometerLedgerMetrics.java
  adapters/out/id/UuidV7IdGenerator.java
  config/ApplicationConfig.java, ClockConfig.java, KafkaTopicConfig.java
src/main/resources/
  application.yml
  db/migration/V1__ledger_schema.sql, V2__seed_settlement_accounts.sql
src/test/java/dev/guillen/ledger/
  architecture/ArchitectureTest.java
  domain/**  unit + jqwik property tests
  support/   TestcontainersConfig, TestSecurityConfig, TestJwts, MutableClock,
             IntegrationTest (base), Api (HTTP helper)
  persistence/DatabaseGuardsIT.java
  api/*IT.java                 endpoint integration tests
  concurrency/ConcurrencyIT.java
  outbox/OutboxRelayIT.java
  reconciliation/ReconciliationIT.java
Dockerfile, .dockerignore, docker-compose.yml, ops/**, k6/transfer-load.js
.github/workflows/ci.yml, codeql.yml, .github/dependabot.yml
README.md, README.pt-BR.md, docs/architecture.md, docs/adr/*.md, docs/runbook.md, docs/load-test.md
```

Test naming: plain `*Test` for unit tests and `*IT` for integration tests. Both
run under `test`, and Docker is required.

---

### Task 1: Scaffold, build, quality gates

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, Gradle wrapper (9.8.0),
  `.gitignore`, `.gitattributes` (`* text=auto eol=lf`, `*.bat eol=crlf`,
  `gradlew eol=lf`), `.editorconfig`
- Create: `src/main/java/dev/guillen/ledger/LedgerApplication.java`,
  `src/main/resources/application.yml`
- Create: `src/test/java/dev/guillen/ledger/support/TestcontainersConfig.java`,
  `IntegrationTest.java`, `src/test/java/dev/guillen/ledger/SmokeIT.java`,
  `architecture/ArchitectureTest.java`

**Interfaces:**
- Produces: `IntegrationTest`, an abstract base annotated `@SpringBootTest(webEnvironment = RANDOM_PORT)`
  with `@Import(TestcontainersConfig.class)` and `@ActiveProfiles("test")`. Its containers are singletons:
  `postgres:17-alpine` and `apache/kafka-native` (a pinned tag), both exposed as `@ServiceConnection` beans.

- [x] **Step 1: Generate the wrapper and write the build**

  The `build.gradle.kts` needs:
  - Plugins: `java`, `jacoco`, `org.springframework.boot` 4.1.1,
    `io.spring.dependency-management` 1.1.7, `com.diffplug.spotless` 8.10.2.
  - Toolchain 25.
  - Main dependencies: `spring-boot-starter-webmvc`, `-jdbc`, `-flyway`,
    `-kafka`, `-security-oauth2-resource-server`, `-actuator`, `-validation`,
    `-opentelemetry`, `org.flywaydb:flyway-database-postgresql`,
    `org.postgresql:postgresql` (runtime), `io.micrometer:micrometer-registry-prometheus`,
    `org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.1`.
  - Test dependencies: `spring-boot-starter-test`, `spring-boot-testcontainers`,
    `org.testcontainers:testcontainers-junit-jupiter`, `testcontainers-postgresql`,
    `testcontainers-kafka` 2.0.5, `com.tngtech.archunit:archunit-junit5:1.5.0`,
    `net.jqwik:jqwik:1.10.1`.
  - Spotless: `googleJavaFormat()` plus `removeUnusedImports()`.
  - JaCoCo: `jacocoTestCoverageVerification` with a LINE minimum of 0.85.
    Exclude `**/config/**` and `**/LedgerApplication*`. Wire it into `check`.

- [x] **Step 2: Write SmokeIT (fails: there is no application class)**

```java
class SmokeIT extends IntegrationTest {
  @Autowired JdbcClient jdbc;
  @Test void contextStartsAgainstRealPostgres() {
    assertThat(jdbc.sql("select 1").query(Integer.class).single()).isEqualTo(1);
  }
}
```

- [x] **Step 3: Run it and confirm the failure**
  - Run `./gradlew test --tests '*SmokeIT'`.
  - Expected: FAIL (compilation / no `@SpringBootConfiguration`).
- [x] **Step 4: Add `LedgerApplication`, `application.yml`, and the empty migration dir**
  - `LedgerApplication` is annotated `@SpringBootApplication` and
    `@ConfigurationPropertiesScan`.
  - In `application.yml`, set `spring.threads.virtual.enabled=true` and
    graceful shutdown. Add the `ledger.*` defaults.
- [x] **Step 5: Add ArchitectureTest**
  - Rules: `domain` depends only on `java..` and `dev.guillen.ledger.domain..`.
    `application` depends only on `java..`, `org.slf4j..`, and domain/application.
  - Adapter isolation: no class in `adapters.in..` depends on `adapters.out..`,
    and vice versa. The out-adapter sub-packages don't depend on each other.
  - Use `allowEmptyShould(true)` for now.
- [x] **Step 6: Run `./gradlew check` and expect it to pass**
- [x] **Step 7: Commit** with `build: scaffold spring boot 4 service with quality gates`

### Task 2: Domain primitives

**Files:**
- Create: `domain/CurrencyCode.java`, `Money.java`, `ErrorCode.java`, `LedgerException.java`, `UuidV7.java`,
  `account/AccountId.java`, `transaction/TransactionId.java`, `hold/HoldId.java`
- Test: `domain/MoneyTest.java`, `CurrencyCodeTest.java`, `UuidV7Test.java`

**Interfaces (Produces):**
```java
public enum CurrencyCode { BRL, USD, EUR;
  public static CurrencyCode parse(String code);            // UNSUPPORTED_CURRENCY on null/unknown/lowercase
  public AccountId settlementAccountId(); }                  // BRL→...0986, USD→...0840, EUR→...0978
public record Money(long amount, CurrencyCode currency) {
  public static final long MAX_AMOUNT = 1_000_000_000_000L;
  // compact ctor: currency non-null; 1 <= amount <= MAX_AMOUNT else LedgerException(VALIDATION_FAILED)
}
public enum ErrorCode { VALIDATION_FAILED, IDEMPOTENCY_KEY_MISSING, ACCOUNT_NOT_FOUND,
  TRANSACTION_NOT_FOUND, HOLD_NOT_FOUND, HOLD_NOT_ACTIVE, HOLD_EXPIRED,
  TRANSACTION_ALREADY_REVERSED, INSUFFICIENT_FUNDS, CURRENCY_MISMATCH, UNSUPPORTED_CURRENCY,
  SAME_ACCOUNT, INVALID_ACCOUNT_TYPE, CAPTURE_EXCEEDS_HOLD, REVERSAL_NOT_ALLOWED,
  IDEMPOTENCY_KEY_REUSED }
public final class LedgerException extends RuntimeException { LedgerException(ErrorCode, String); ErrorCode code(); }
public final class UuidV7 { static UUID from(long epochMillis, RandomGenerator random); }
public record AccountId(UUID value) {}  // + static of(String) not needed; non-null check
public record TransactionId(UUID value) {}  public record HoldId(UUID value) {}
```
Settlement ids: `00000000-0000-7000-8000-000000000986` (BRL), `…0840` (USD),
`…0978` (EUR).

- [x] **Step 1: Write the failing tests**
  - Money rejects 0, −1, and `MAX_AMOUNT + 1`, and accepts 1 and `MAX_AMOUNT`.
  - `CurrencyCode.parse` accepts `"BRL"` and rejects `"brl"`, `"XYZ"`, `null`,
    and `""` with `UNSUPPORTED_CURRENCY`.
  - UuidV7:
    - version is 7 and the variant is IETF;
    - the first 48 bits equal the millis;
    - 10,000 ids generated with increasing millis sort ascending.
- [x] **Step 2: Run the tests and see them FAIL**
- [x] **Step 3: Implement**
  - `UuidV7`: `msb = (millis << 16) | 0x7000 | (rand12)` and
    `lsb = (rand62) | 0x8000_0000_0000_0000L`, after clearing the top 2 bits.
- [x] **Step 4: Run the tests and see them PASS**
- [x] **Step 5: Commit** with `feat(domain): money, currency, ids, error codes`

### Task 3: Accounts, transactions, posting engine

**Files:**
- Create: `domain/account/AccountType.java`, `Account.java`, `domain/transaction/*`
- Test: `domain/account/AccountTest.java`, `domain/transaction/LedgerTransactionTest.java`, `LedgerTest.java`

**Interfaces (Produces):**
```java
public final class Account {
  public static Account openCustomer(AccountId id, String ownerId, CurrencyCode currency, Instant now);
  public static Account restore(AccountId id, String ownerId, AccountType type, CurrencyCode currency,
                                long balance, long heldAmount, Instant createdAt);
  public AccountId id(); String ownerId(); AccountType type(); CurrencyCode currency();
  public long balance(); long heldAmount(); long availableBalance(); Instant createdAt();
  public boolean isCustomer(); boolean isOwnedBy(String subject);
  public void checkCanApply(long signedAmount);   // CUSTOMER && amount<0 && available+amount<0 → INSUFFICIENT_FUNDS
  void apply(long signedAmount);                  // package-private to domain via Ledger; uses addExact
  public void placeHold(long amount);             // INSUFFICIENT_FUNDS if available < amount
  public void releaseHold(long amount);           // IllegalStateException if heldAmount < amount
}
public enum TransactionType { DEPOSIT, WITHDRAWAL, TRANSFER, HOLD_CAPTURE, REVERSAL }
public record Posting(AccountId accountId, long amount) {}          // amount != 0
public record Entry(AccountId accountId, long amount, long balanceAfter) {}
public record LedgerTransaction(TransactionId id, TransactionType type, CurrencyCode currency,
    List<Posting> postings, String description, TransactionId reverses, Instant createdAt) {
  // compact ctor: >=2 postings, distinct accounts, sum==0 (addExact), description <= 500 chars
  public static LedgerTransaction deposit(TransactionId id, Account settlement, Account target, Money m, String d, Instant now);
  public static LedgerTransaction withdrawal(TransactionId id, Account source, Account settlement, Money m, String d, Instant now);
  public static LedgerTransaction transfer(TransactionId id, Account source, Account destination, Money m, String d, Instant now);
  public static LedgerTransaction holdCapture(TransactionId id, Account source, Account destination, long amount, HoldId hold, Instant now);
  public LedgerTransaction reverse(TransactionId id, String reason, Instant now); // REVERSAL_NOT_ALLOWED if type==REVERSAL
  public Set<AccountId> accountIds();
}
public final class Ledger {
  public static List<Entry> post(LedgerTransaction tx, Map<AccountId, Account> accounts);
  // phase 1: every account present (IllegalStateException), currency == tx.currency (CURRENCY_MISMATCH),
  //          checkCanApply for all; phase 2: apply all, return entries in posting order
}
```
Factory rules:
- **Customer checks:** client-supplied accounts must be customers
  (`INVALID_ACCOUNT_TYPE`). Deposits and withdrawals require the settlement
  account to be `SYSTEM` (`IllegalArgumentException`).
- **Currency:** `m.currency()` must equal every account's currency
  (`CURRENCY_MISMATCH`).
- **Transfers:** `source.equals(destination)` is `SAME_ACCOUNT`.

- [x] **Step 1: Write the failing tests**
  - Deposit postings are `[settlement −x, target +x]`, and a deposit to a
    SYSTEM target gives `INVALID_ACCOUNT_TYPE`.
  - A BRL deposit into a USD account gives `CURRENCY_MISMATCH`.
  - A transfer to self gives `SAME_ACCOUNT`.
  - The `LedgerTransaction` ctor rejects an unbalanced list, one posting, a
    zero amount, and duplicate accounts.
  - `reverse` negates every posting and sets `reverses`. Reversing a reversal
    gives `REVERSAL_NOT_ALLOWED`.
  - `Ledger.post`:
    - applies the balances and returns the `balanceAfter` values;
    - rejects an overdraft of a customer (`INSUFFICIENT_FUNDS`) and leaves
      **no account mutated**;
    - lets a settlement account go negative;
    - does not let a held amount be spent: with balance 100 and held 60, a debit
      of 50 fails;
    - propagates `ArithmeticException` on overflow.
- [x] **Step 2: Run the tests and see them FAIL**
- [x] **Step 3: Implement**
- [x] **Step 4: Run the tests and see them PASS**
- [x] **Step 5: Commit** with `feat(domain): accounts, double-entry transactions and posting engine`

### Task 4: Holds state machine

**Files:** Create `domain/hold/HoldStatus.java`, `Hold.java`. Test: `domain/hold/HoldTest.java`

**Interfaces (Produces):**
```java
public enum HoldStatus { ACTIVE, CAPTURED, VOIDED, EXPIRED }
public final class Hold {
  public static final Duration MIN_TTL = Duration.ofSeconds(60), MAX_TTL = Duration.ofDays(7);
  public static Hold authorize(HoldId id, Account source, Account destination, Money amount, Duration ttl, Instant now);
  public static Hold restore(HoldId id, AccountId accountId, AccountId destinationAccountId, CurrencyCode currency,
      long amount, HoldStatus status, Instant expiresAt, Long capturedAmount, TransactionId captureTransactionId,
      Instant createdAt, Instant updatedAt);
  public LedgerTransaction capture(long amount, TransactionId txId, Account source, Account destination, Instant now);
  public void voidHold(Account source, Instant now);
  public void expire(Account source, Instant now);           // requires ACTIVE and now >= expiresAt
  public boolean isExpiredAt(Instant now);
  // getters: id(), accountId(), destinationAccountId(), currency(), amount(), status(), expiresAt(),
  //          capturedAmount(), captureTransactionId(), createdAt(), updatedAt()
}
```
Rules:
- **Authorize:** requires distinct customer accounts in the money currency.
  Holds are always a TTL within [MIN, MAX] (`VALIDATION_FAILED` otherwise).
  Calls `source.placeHold`.
- **Capture:**
  - `status != ACTIVE` gives `HOLD_NOT_ACTIVE`;
  - `now >= expiresAt` gives `HOLD_EXPIRED`;
  - an amount `< 1` or `> amount` gives `CAPTURE_EXCEEDS_HOLD`;
  - otherwise it releases the whole hold, builds `holdCapture` with the
    description `"capture of hold <id>"`, and sets CAPTURED, the captured amount,
    and the tx id. The caller posts the returned tx through `Ledger.post`.
- **Void / expire:** release and set the status. The source must match
  `accountId` (`IllegalArgumentException`).

- [x] **Step 1: Write the failing tests**
  - Authorize reduces the available balance but not the balance.
  - Authorize beyond the available balance gives `INSUFFICIENT_FUNDS`.
  - A TTL of 59s or 8d is rejected.
  - A full capture moves the money.
  - A partial capture of 30 on a hold of 100 releases the other 70.
  - A capture above the hold amount is rejected.
  - A double capture gives `HOLD_NOT_ACTIVE`.
  - A capture at `expiresAt` gives `HOLD_EXPIRED`.
  - Void releases the hold, and a void after a capture gives `HOLD_NOT_ACTIVE`.
  - Expire before `expiresAt` gives `IllegalStateException`.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(domain): two-phase holds`

### Task 5: Property-based invariant tests

**Files:** Test: `domain/LedgerInvariantsProperties.java` (jqwik)

- [x] **Step 1: Write the property**
  - Generate 1–60 random actions over 4 customer accounts plus the BRL
    settlement account: `Deposit(i, amt)`, `Withdraw(i, amt)`,
    `Transfer(i, j, amt)`, `Authorize(i, j, amt)`, `Capture(k, amt)`,
    `Void(k)`, `Reverse(k)` (k indexes previously created holds/transactions
    modulo size), with `amt` in 1..10_000.
  - Apply each action with the domain API. A `LedgerException` means a
    legitimate rejection; any other exception fails the property.
  - Keep a journal of the posted `LedgerTransaction`s and the set of reversed
    ids (the application's check, re-implemented).
  - After every action, assert:
    - **G2:** the sum of balances is 0;
    - **G1:** each balance equals the sum of that account's postings in the
      journal;
    - **G3:** every customer has balance ≥ 0 and available ≥ 0;
    - **H1:** `heldAmount` equals the sum of that account's ACTIVE holds;
    - **T1:** every journal transaction sums to 0.
- [x] **Step 2: Run it** with `./gradlew test --tests '*LedgerInvariantsProperties'`.
  - Expected: PASS (1,000 tries). If it fails, apply systematic debugging to the
    domain, not to the test.
- [x] **Step 3: Commit** with `test(domain): property-based ledger invariants`

### Task 6: Database schema and guards

**Files:**
- Create: `db/migration/V1__ledger_schema.sql`, `V2__seed_settlement_accounts.sql`
- Test: `persistence/DatabaseGuardsIT.java`

`V1__ledger_schema.sql`:
```sql
CREATE TABLE accounts (
  id          uuid PRIMARY KEY,
  owner_id    varchar(255) NOT NULL,
  type        varchar(16)  NOT NULL CHECK (type IN ('CUSTOMER', 'SYSTEM')),
  currency    char(3)      NOT NULL,
  balance     bigint       NOT NULL DEFAULT 0,
  held_amount bigint       NOT NULL DEFAULT 0 CHECK (held_amount >= 0),
  created_at  timestamptz  NOT NULL,
  updated_at  timestamptz  NOT NULL,
  CONSTRAINT customer_funds_non_negative
    CHECK (type = 'SYSTEM' OR (balance >= 0 AND balance - held_amount >= 0))
);
CREATE INDEX accounts_owner_idx ON accounts (owner_id, created_at);
CREATE UNIQUE INDEX accounts_one_system_per_currency ON accounts (currency) WHERE type = 'SYSTEM';

CREATE TABLE ledger_transactions (
  id                      uuid PRIMARY KEY,
  type                    varchar(16) NOT NULL,
  currency                char(3)     NOT NULL,
  description             varchar(500),
  reverses_transaction_id uuid REFERENCES ledger_transactions (id),
  created_at              timestamptz NOT NULL
);
CREATE UNIQUE INDEX ledger_transactions_reversed_once
  ON ledger_transactions (reverses_transaction_id) WHERE reverses_transaction_id IS NOT NULL;

CREATE TABLE postings (
  seq            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  transaction_id uuid   NOT NULL REFERENCES ledger_transactions (id),
  account_id     uuid   NOT NULL REFERENCES accounts (id),
  amount         bigint NOT NULL CHECK (amount <> 0),
  balance_after  bigint NOT NULL,
  created_at     timestamptz NOT NULL,
  CONSTRAINT postings_one_per_account UNIQUE (transaction_id, account_id)
);
CREATE INDEX postings_statement_idx ON postings (account_id, seq DESC);

CREATE FUNCTION forbid_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END $$;
CREATE TRIGGER ledger_transactions_append_only BEFORE UPDATE OR DELETE ON ledger_transactions
  FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER ledger_transactions_no_truncate BEFORE TRUNCATE ON ledger_transactions
  FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER postings_append_only BEFORE UPDATE OR DELETE ON postings
  FOR EACH ROW EXECUTE FUNCTION forbid_mutation();
CREATE TRIGGER postings_no_truncate BEFORE TRUNCATE ON postings
  FOR EACH STATEMENT EXECUTE FUNCTION forbid_mutation();

CREATE FUNCTION check_transaction_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE total bigint; n int; tx_currency char(3);
BEGIN
  SELECT COALESCE(SUM(amount), 0), COUNT(*) INTO total, n FROM postings WHERE transaction_id = NEW.transaction_id;
  IF total <> 0 OR n < 2 THEN
    RAISE EXCEPTION 'transaction % is unbalanced (sum %, postings %)', NEW.transaction_id, total, n
      USING ERRCODE = 'check_violation';
  END IF;
  SELECT currency INTO tx_currency FROM ledger_transactions WHERE id = NEW.transaction_id;
  IF EXISTS (SELECT 1 FROM accounts WHERE id = NEW.account_id AND currency <> tx_currency) THEN
    RAISE EXCEPTION 'posting currency mismatch in transaction %', NEW.transaction_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER postings_balanced AFTER INSERT ON postings
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_transaction_balanced();

CREATE TABLE holds (
  id                     uuid PRIMARY KEY,
  account_id             uuid        NOT NULL REFERENCES accounts (id),
  destination_account_id uuid        NOT NULL REFERENCES accounts (id),
  currency               char(3)     NOT NULL,
  amount                 bigint      NOT NULL CHECK (amount > 0),
  status                 varchar(16) NOT NULL CHECK (status IN ('ACTIVE','CAPTURED','VOIDED','EXPIRED')),
  expires_at             timestamptz NOT NULL,
  captured_amount        bigint CHECK (captured_amount > 0 AND captured_amount <= amount),
  capture_transaction_id uuid REFERENCES ledger_transactions (id),
  created_at             timestamptz NOT NULL,
  updated_at             timestamptz NOT NULL
);
CREATE INDEX holds_active_expiry_idx ON holds (expires_at) WHERE status = 'ACTIVE';
CREATE INDEX holds_active_account_idx ON holds (account_id) WHERE status = 'ACTIVE';

CREATE TABLE idempotency_keys (
  caller_id       varchar(255) NOT NULL,
  idempotency_key varchar(255) NOT NULL,
  fingerprint     char(64)     NOT NULL,
  resource_type   varchar(32),
  resource_id     uuid,
  created_at      timestamptz  NOT NULL,
  PRIMARY KEY (caller_id, idempotency_key)
);
CREATE INDEX idempotency_keys_created_idx ON idempotency_keys (created_at);

CREATE TABLE outbox_events (
  id             uuid PRIMARY KEY,
  aggregate_type varchar(32)  NOT NULL,
  aggregate_id   uuid         NOT NULL,
  event_type     varchar(64)  NOT NULL,
  payload        jsonb        NOT NULL,
  created_at     timestamptz  NOT NULL,
  published_at   timestamptz,
  attempts       int          NOT NULL DEFAULT 0,
  last_error     varchar(1000)
);
CREATE INDEX outbox_unpublished_idx ON outbox_events (created_at, id) WHERE published_at IS NULL;
CREATE INDEX outbox_published_idx ON outbox_events (published_at) WHERE published_at IS NOT NULL;
```
`V2` inserts the three SYSTEM settlement accounts (`owner_id = 'system'`) using
the ids from Task 2.

- [x] **Step 1: Write the failing tests** in `DatabaseGuardsIT` (direct SQL)
  - `UPDATE` / `DELETE` / `TRUNCATE` on postings and on ledger_transactions
    raise errors.
  - Inserting an unbalanced posting set inside a transaction fails at commit.
  - A posting whose currency differs from its transaction fails at commit.
  - A customer row with a negative balance, or with held > balance, violates
    the check.
  - A second reversal of the same tx violates the unique index.
  - The seeded settlement accounts exist.
- [x] **Step 2: Run the tests and confirm they FAIL** (the tables are missing)
- [x] **Step 3: Add the migrations**
- [x] **Step 4: Run the tests and confirm they PASS**
- [x] **Step 5: Commit** with `feat(db): ledger schema with append-only and balance guards`

### Task 7: Ports and JDBC persistence adapters

**Files:**
- Create: `application/port/*.java`, `adapters/out/persistence/*.java` (except
  idempotency and reconciliation), `adapters/out/id/UuidV7IdGenerator.java`
- Test: `persistence/JdbcRepositoriesIT.java`

**Interfaces (Produces):**
```java
public interface AccountRepository {
  void insert(Account account);
  Optional<Account> findById(AccountId id);
  List<Account> findAllByIds(Collection<AccountId> ids);
  List<Account> findByOwner(String ownerId);                         // ordered by created_at
  Map<AccountId, Account> lockAll(Collection<AccountId> ids);        // ORDER BY id FOR UPDATE; missing ids absent
  void saveBalances(Collection<Account> accounts);                   // UPDATE balance, held_amount, updated_at
}
public interface TransactionRepository {
  void insert(LedgerTransaction tx, List<Entry> entries);
  Optional<LedgerTransaction> findById(TransactionId id);
  Optional<TransactionId> findReversalOf(TransactionId id);
  List<StatementEntry> findStatement(AccountId id, Long beforeSeq, int limit);   // seq DESC
}
public interface HoldRepository {
  void insert(Hold hold); void update(Hold hold);
  Optional<Hold> findById(HoldId id);
  Optional<Hold> lockById(HoldId id);                                 // FOR UPDATE
  List<Hold> lockDueForExpiry(Instant now, int limit);                // ACTIVE & expires_at<=now, FOR UPDATE SKIP LOCKED
}
public interface IdGenerator { UUID next(); }
public interface TransactionRunner { <T> T inTransaction(Supplier<T> work); }
public record StatementEntry(long seq, TransactionId transactionId, TransactionType type, long amount,
                             long balanceAfter, String description, Instant createdAt) {}  // in application.account
```
`JdbcTransactionRepository.insert` maps a `DuplicateKeyException` on
`ledger_transactions_reversed_once` to `LedgerException(TRANSACTION_ALREADY_REVERSED)`.

- [x] **Step 1: Write the failing tests**
  - insert/find round-trips for accounts, transactions (postings in order), and
    holds;
  - `lockAll` returns every requested existing account and omits missing ones;
  - `lockAll` blocks a concurrent `lockAll` on the same id until commit. Check
    this with two threads and `TransactionRunner`: the second thread's
    timestamp comes after the first commit;
  - `findStatement` pages with `beforeSeq`;
  - `lockDueForExpiry` skips rows already locked by another transaction.
- [x] **Step 2: Run them and confirm they FAIL.**
- [x] **Step 3: Implement** using `JdbcClient` with named params and explicit
  row mappers. Map `timestamptz` ↔ `Instant` through `OffsetDateTime`.
- [x] **Step 4: Run them and confirm they PASS.**
- [x] **Step 5: Commit** with `feat(persistence): jdbc repositories with ordered row locking`

### Task 8: Idempotency

**Files:**
- Create: `application/idempotency/*`, `application/port/IdempotencyRepository.java`,
  `adapters/out/persistence/JdbcIdempotencyRepository.java`
- Test: `application/idempotency/IdempotencyServiceTest.java` (with a
  hand-written in-memory fake repo), plus `persistence/JdbcIdempotencyRepositoryIT.java`

**Interfaces (Produces):**
```java
public record IdempotencyRequest(String callerId, String key, String fingerprint) {}
public enum ResourceType { ACCOUNT, TRANSACTION, HOLD }
public record IdempotentResult<T>(T value, boolean replayed) {}
public record IdempotencyRecord(String callerId, String key, String fingerprint,
                                ResourceType resourceType, UUID resourceId, Instant createdAt) {}
public interface IdempotencyRepository {
  boolean tryInsert(String callerId, String key, String fingerprint, Instant now); // ON CONFLICT DO NOTHING
  Optional<IdempotencyRecord> find(String callerId, String key);
  void complete(String callerId, String key, ResourceType type, UUID resourceId);
  int deleteCreatedBefore(Instant cutoff);
}
public final class IdempotencyService {
  public IdempotencyService(IdempotencyRepository repo, Clock clock);
  // MUST be called inside TransactionRunner.inTransaction
  public <T> IdempotentResult<T> execute(IdempotencyRequest req, ResourceType type,
                                         Supplier<UUID> action, Function<UUID, T> loader);
}
```
Behavior:
- If `tryInsert` returns true, run `action`, then `complete`, then return
  `loader(id)` with `replayed = false`.
- Otherwise, `find`:
  - a fingerprint differs, or the type differs → `IDEMPOTENCY_KEY_REUSED`;
  - the resource is null → `IllegalStateException`. This cannot happen after a
    commit and is only a guard.
  - otherwise → `loader(resourceId)` with `replayed = true`.

- [x] **Step 1: Write the failing tests**
  - A first call executes once.
  - A second call with the same fingerprint does not execute and has
    `replayed == true`.
  - A different fingerprint gives `IDEMPOTENCY_KEY_REUSED`.
  - Two callers with the same key are independent.
  - Repo IT: `tryInsert` returns false on the second insert, and
    `deleteCreatedBefore` removes only old rows.
- [x] **Step 2: Run them and confirm they FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and confirm they PASS.**
- [x] **Step 5: Commit** with `feat(idempotency): per-caller idempotency keys with fingerprint check`

### Task 9: Security, errors, and the accounts slice (first vertical slice)

**Files:**
- Create: `application/Caller.java`, `AccessPolicy.java`,
  `application/account/AccountService.java`, `StatementPage.java`,
  `application/posting/PostingService.java`, `application/port/DomainEventOutbox.java`,
  `LedgerMetrics.java`
- Create: temporary no-op adapters: `adapters/out/outbox/JdbcDomainEventOutbox.java`
  (a real insert comes in Task 14; for now it inserts rows but nothing relays
  them) and `adapters/out/metrics/MicrometerLedgerMetrics.java` (counters)
- Create: `adapters/in/web/{SecurityConfig, ProblemAuthenticationEntryPoint, ProblemAccessDeniedHandler,
  Callers, IdempotencyHeaders, RequestFingerprint, ApiExceptionHandler, ErrorStatus, AccountController}`,
  `dto/{OpenAccountRequest, AccountResponse}`
- Create: `config/ApplicationConfig.java`, `ClockConfig.java`
- Test support: `support/{TestSecurityConfig, TestJwts, MutableClock, Api}`
- Test: `api/AccountsApiIT.java`, `api/SecurityApiIT.java`, `adapters/in/web/RequestFingerprintTest.java`

**Interfaces (Produces):**
```java
public record Caller(String subject, boolean operator) {}
public final class AccessPolicy {
  public static void requireAccountAccess(Caller c, Account a);     // !operator && !owned → ACCOUNT_NOT_FOUND
}
public interface DomainEventOutbox { void append(DomainEvent event); }
public interface LedgerMetrics { void transactionPosted(TransactionType t); void holdEvent(String event);
                                 void reconciliationMismatches(int count); }
public final class AccountService {
  public IdempotentResult<Account> open(Caller c, IdempotencyRequest r, CurrencyCode currency);
  public Account get(Caller c, AccountId id);
  public List<Account> listMine(Caller c);
  public StatementPage statement(Caller c, AccountId id, Long beforeSeq, int limit);
}
public record StatementPage(List<StatementEntry> items, Long nextBeforeSeq) {}
public final class PostingService {   // call with accounts already locked
  public LedgerTransaction post(LedgerTransaction tx, Map<AccountId, Account> locked);
  // Ledger.post → accounts.saveBalances(affected) → transactions.insert → outbox.append(TransactionPosted) → metrics
}
// web
final class RequestFingerprint { static String of(String method, String path, Object body, JsonMapper mapper); } // sha256 hex
final class IdempotencyHeaders { static final String KEY = "Idempotency-Key", REPLAYED = "Idempotent-Replayed";
                                 static String validate(String raw); }  // null/blank → IDEMPOTENCY_KEY_MISSING; bad chars/len → VALIDATION_FAILED
final class Callers { static Caller from(Jwt jwt); }                     // operator = scope contains ledger:operator
```
Test support:
- `TestJwts` generates one RSA-2048 key pair per JVM. It exposes
  `token(String sub, String scopes)`, `expiredToken(...)`,
  `tokenWithIssuer(...)`, and `tokenSignedByOtherKey(...)`.
- `TestSecurityConfig` exposes a `@Bean JwtDecoder` using
  `NimbusJwtDecoder.withPublicKey(TestJwts.publicKey())`, with validators for
  timestamps and issuer `https://test-issuer`.
- `Api` is a small `RestClient` wrapper returning
  `Response(int status, JsonNode body, HttpHeaders headers)`, with helpers such
  as `openAccount(token, currency)` and `deposit(...)`.

Security matrix:
- **Operator-only:** `POST /v1/deposits`, `/v1/transactions/*/reversal`, and
  `/v1/holds/**` (all methods).
- **Wallet or operator:** the rest of `/v1/**`.
- **Public:** `/v3/api-docs/**`, `/swagger-ui/**`, `/swagger-ui.html`.

- [x] **Step 1: Write the failing tests**
  - `AccountsApiIT`:
    - opening an account returns 201 with balance 0 and the owner equal to `sub`;
    - replaying the same key gives the same id with `Idempotent-Replayed: true`;
    - the same key with a different currency gives 422
      `IDEMPOTENCY_KEY_REUSED`;
    - a missing key gives 400 `IDEMPOTENCY_KEY_MISSING`;
    - `"brl"` gives 422 `UNSUPPORTED_CURRENCY`;
    - `GET` another user's account gives 404 `ACCOUNT_NOT_FOUND`, and the
      operator can read it;
    - listing returns only the caller's accounts.
  - `SecurityApiIT`:
    - no token gives 401 problem+json;
    - an expired token gives 401;
    - a wrong issuer gives 401;
    - a bad signature gives 401;
    - a wallet token calling `POST /v1/deposits` gives 403 problem+json;
    - `/v3/api-docs` returns 200 without a token.
  - `RequestFingerprintTest`: the same body with different path → different
    hash; the same body and path → the same hash.
- [x] **Step 2: Run them and confirm they FAIL.**
- [x] **Step 3: Implement**
  - `ApiExceptionHandler`:
    - extends `ResponseEntityExceptionHandler` and maps to `ProblemDetail`
      with `type=https://ledger.guillen.dev/problems/<code-kebab>`;
    - properties `code` and `traceId`, the latter from
      `Tracer.currentSpan()` when present;
    - `MethodArgumentNotValid` → 400 with an `errors: [{field, message}]` list;
    - `HttpMessageNotReadable`, `MethodArgumentTypeMismatch`, and
      `HandlerMethodValidation` → 400 `VALIDATION_FAILED`;
    - `LedgerException` → `ErrorStatus.of(code)`;
    - other exceptions → 500 `INTERNAL_ERROR`, logged at ERROR.
  - `ErrorStatus` maps error codes to statuses per spec §6.
- [x] **Step 4: Run them and confirm they PASS.**
- [x] **Step 5: Commit** with `feat(api): jwt security, problem details and accounts endpoints`

### Task 10: Deposits, withdrawals, transfers, statement

**Files:**
- Create: `application/movement/MovementService.java`,
  `adapters/in/web/{MovementController, StatementCursor}`,
  `dto/{DepositRequest, WithdrawalRequest, TransferRequest, TransactionResponse, PostingResponse,
  StatementResponse, StatementEntryResponse}`
- Create: `application/transaction/TransactionDetails.java` (used as the response
  model for all transaction endpoints)
- Modify: `AccountController`, which gains `GET /v1/accounts/{id}/entries`
- Test: `api/MovementsApiIT.java`, `api/StatementApiIT.java`,
  `api/InputValidationApiIT.java`, `adapters/in/web/StatementCursorTest.java`

**Interfaces (Produces):**
```java
public record TransactionDetails(LedgerTransaction transaction, TransactionId reversedBy) {}
public final class MovementService {
  public IdempotentResult<TransactionDetails> deposit(Caller c, IdempotencyRequest r, AccountId target, Money m, String description);
  public IdempotentResult<TransactionDetails> withdraw(Caller c, IdempotencyRequest r, AccountId source, Money m, String description);
  public IdempotentResult<TransactionDetails> transfer(Caller c, IdempotencyRequest r, AccountId source, AccountId destination, Money m, String description);
}
final class StatementCursor { static String encode(long seq); static long decode(String token); } // base64url("v1:"+seq); garbage → VALIDATION_FAILED
```
Flow inside `runner.inTransaction(() -> idempotency.execute(...))`:
1. `lockAll({ids})`. A missing id gives `ACCOUNT_NOT_FOUND`.
2. `AccessPolicy` on the debited customer account (withdraw source, transfer
   source). Deposits are operator-only, which the web layer enforces.
3. Build the domain transaction.
4. `postingService.post`.
5. Return the tx id.

Destination accounts are **not** ownership-checked, because P2P transfers are
allowed, but they must exist and be CUSTOMER accounts. Request DTO validation:
- `amount` is `@Positive @Max(1_000_000_000_000L)` on a `Long`;
- `currency` is `@NotBlank`;
- `description` is `@Size(max = 500)`;
- ids are `UUID`;
- Jackson deserialization rejects `10.5`, `"100"`, and unknown properties.
  Configure `spring.jackson` to fail on unknown properties, disable coercion of
  floats to ints, and disable coercion of strings to numbers. Verify the Boot 4
  property names in the Jackson 3 docs, or use a
  `JsonMapperBuilderCustomizer` bean.

- [x] **Step 1: Write the failing tests**
  - `MovementsApiIT`:
    - an operator deposit of 10_000 gives 201; the account balance is then
      10_000 and the settlement account is −10_000 or less;
    - a wallet transfer of 2_500 to another user gives 201, and both balances
      are right;
    - a transfer beyond the balance gives 422 `INSUFFICIENT_FUNDS`, and neither
      balance changes;
    - a transfer from someone else's account gives 404;
    - a transfer to self gives 422 `SAME_ACCOUNT`;
    - a transfer to a settlement id gives 422 `INVALID_ACCOUNT_TYPE`;
    - a transfer BRL→USD account gives 422 `CURRENCY_MISMATCH`;
    - a currency field that differs from the account currency gives 422
      `CURRENCY_MISMATCH`;
    - a withdrawal reduces the balance;
    - an idempotent replay of a transfer returns the same transaction id, and
      the balance moves only once;
    - **(Review Focus 2)** a key used for a transfer and then reused for a
      withdrawal with an identical body gives 422 `IDEMPOTENCY_KEY_REUSED`;
    - a failed transfer (insufficient funds) retried with the same key after a
      deposit succeeds, because failures are not recorded.
  - `StatementApiIT`:
    - with 5 movements, `limit=2` yields pages of 2, 2, 1 in newest-first order
      with correct `balanceAfter`, and the last page has `nextCursor` null;
    - **(Review Focus 4)** a new transfer between page 1 and page 2 does not
      appear in page 2 and causes no duplicates;
    - a garbage cursor gives 400;
    - `limit=0` or `limit=101` gives 400.
  - **(Review Focus 3)** `InputValidationApiIT`, parameterized:
    - amount `10.5`, `"100"`, `0`, `-1`, or `1000000000001` gives 400
      `VALIDATION_FAILED`;
    - an invalid JSON body gives 400;
    - a non-UUID account id in the body gives 400;
    - a non-UUID path id gives 400;
    - an unknown field gives 400;
    - a description of 501 chars gives 400;
    - none of these returns 500.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(api): deposits, withdrawals, transfers and paginated statement`

### Task 11: Transaction lookup and reversal

**Files:**
- Create: `application/transaction/TransactionService.java`,
  `adapters/in/web/TransactionController.java`, `dto/ReversalRequest.java`
- Test: `api/TransactionsApiIT.java`

**Interfaces (Produces):**
```java
public final class TransactionService {
  public TransactionDetails get(Caller c, TransactionId id);  // non-operator must own ≥1 posting account else TRANSACTION_NOT_FOUND
  public IdempotentResult<TransactionDetails> reverse(Caller c, IdempotencyRequest r, TransactionId id, String reason);
}
```
Reverse flow:
1. `findById`. If absent, `TRANSACTION_NOT_FOUND`.
2. If the type is REVERSAL, `REVERSAL_NOT_ALLOWED`.
3. `lockAll(original.accountIds())`.
4. Check `findReversalOf`. If present, `TRANSACTION_ALREADY_REVERSED`.
5. Call `original.reverse(...)`, then `postingService.post`.

- [x] **Step 1: Write the failing tests**
  - A payer or payee can `GET` the transfer, and a third party gets 404.
  - Reversing a transfer restores both balances.
  - `GET` of the original then shows `reversedByTransactionId`.
  - A second reversal with a new key gives 409 `TRANSACTION_ALREADY_REVERSED`.
  - Reversing the reversal gives 422 `REVERSAL_NOT_ALLOWED`.
  - Reversing a transfer whose payee has spent the money gives 422
    `INSUFFICIENT_FUNDS`.
  - A wallet token calling reversal gets 403.
  - Reversing a deposit returns the money to settlement.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(api): transaction lookup and reversals`

### Task 12: Holds API and expiry

**Files:**
- Create: `application/hold/HoldService.java`,
  `adapters/out/persistence/JdbcHoldRepository.java` (if not done in Task 7),
  `adapters/in/web/HoldController.java`,
  `dto/{AuthorizeHoldRequest, CaptureHoldRequest, HoldResponse}`
- Test: `api/HoldsApiIT.java`

**Interfaces (Produces):**
```java
public final class HoldService {
  public IdempotentResult<Hold> authorize(Caller c, IdempotencyRequest r, AccountId source, AccountId destination,
                                          Money m, Duration ttl);
  public IdempotentResult<Hold> capture(Caller c, IdempotencyRequest r, HoldId id, long amount);
  public IdempotentResult<Hold> voidHold(Caller c, IdempotencyRequest r, HoldId id);
  public Hold get(Caller c, HoldId id);
  public int expireDue(int batchSize);   // one transaction per batch; returns count expired
}
```
- **Lock order:** capture, void, and expire all run `holds.lockById` /
  `lockDueForExpiry` first, then `accounts.lockAll`.
- **Events:** `HoldAuthorized`, `HoldCaptured` (and `TransactionPosted` via
  `PostingService`), `HoldVoided`, `HoldExpired`, plus `metrics.holdEvent(...)`.
- **Expiry test:** use `MutableClock` (it replaces the `Clock` bean in the test
  config) and call `holdService.expireDue(100)` directly.

- [x] **Step 1: Write the failing tests**
  - Authorize 4_000 on a balance of 10_000: available becomes 6_000 and the
    balance stays 10_000.
  - Authorize beyond available gives 422 `INSUFFICIENT_FUNDS`.
  - A partial capture of 1_500:
    - moves 1_500 to the destination;
    - sets available on the source to 8_500;
    - makes the hold `CAPTURED` with `captureTransactionId` set.
  - Voiding restores available.
  - Capture after void gives 409 `HOLD_NOT_ACTIVE`.
  - With the clock advanced past `expiresAt`:
    - capture gives 409 `HOLD_EXPIRED`;
    - `expireDue` expires the hold and restores available.
  - A capture amount above the hold gives 422 `CAPTURE_EXCEEDS_HOLD`.
  - A wallet token gets 403.
  - `expiresInSeconds=30` gives 400.
  - An idempotent replay of capture returns the same hold without a second
    posting.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(api): two-phase holds with capture, void and expiry`

### Task 13: Concurrency suite

**Files:** Test: `concurrency/ConcurrencyIT.java`. Create
`application/reconciliation/*` and `adapters/out/persistence/JdbcReconciliationQueries.java`
here, because the tests assert through them.

**Interfaces (Produces):**
```java
public record Mismatch(String invariant, String subject, String detail) {}
public record ReconciliationReport(Instant checkedAt, List<Mismatch> mismatches) { boolean clean(); }
public interface ReconciliationQueries {
  List<Mismatch> balanceVersusPostings();   // G1
  List<Mismatch> currencyTotals();          // G2
  List<Mismatch> negativeCustomerFunds();   // G3
  List<Mismatch> heldVersusActiveHolds();   // G4
}
public final class ReconciliationService { public ReconciliationReport reconcile(); } // logs each mismatch at ERROR, metrics
```
Tests, using real HTTP with a fixed thread pool of 32:
- **Double spend.** Balance 1_000; 50 concurrent withdrawals of 100, each with a
  distinct key. Exactly 10 get 201 and 40 get 422. The final balance is 0.
- **Idempotency race.** 30 concurrent identical transfers with the same key. All
  of them return 201 with the same transaction id, and the balance moves once.
- **Transfer storm.** 8 accounts each funded with 100_000; 400 random transfers
  among them (random amounts 1..5_000). The sum of the 8 balances is unchanged,
  and `reconcile().clean()` is true.
- **Deadlock freedom.** 200 transfers alternating A→B and B→A concurrently. All
  complete (with either 201 or 422) within 30 s, and none returns 500.
- **(Review Focus 1)** One hold of 1_000. Concurrently fire 10 captures, 10 voids,
  and 5 `expireDue` calls with the clock past expiry. At most one capture or
  void succeeds, or the hold ends up EXPIRED. `held_amount` is 0, and
  `reconcile().clean()` holds.

- [x] **Step 1: Write the tests.** They should pass if Tasks 7–12 are right. If
  one fails, use systematic-debugging before touching production code.
- [x] **Step 2: Run** `./gradlew test --tests '*ConcurrencyIT'` and expect PASS.
- [x] **Step 3: Run** `./gradlew check` and expect PASS.
- [x] **Step 4: Commit** with `test: concurrency suite and reconciliation queries`
- [x] **Step 5: REVIEW ROUND 1.**
  - Dispatch an independent code reviewer
    (superpowers:requesting-code-review) over the range from the first commit to
    HEAD.
  - Process the feedback with superpowers:receiving-code-review. Fix the valid
    issues, each with a test, and commit.

### Task 14: Transactional outbox → Kafka

**Files:**
- Create: `domain/event/*` (if not complete), `adapters/out/outbox/{JdbcDomainEventOutbox (finalize), EventEnvelope,
  OutboxRelay, OutboxHousekeeping}`, `config/KafkaTopicConfig.java`
- Test: `outbox/OutboxRelayIT.java`

**Interfaces (Produces):**
```java
public sealed interface DomainEvent permits AccountOpened, TransactionPosted, HoldAuthorized, HoldCaptured,
    HoldVoided, HoldExpired { String aggregateType(); UUID aggregateId(); Instant occurredAt(); }
// eventType = simple class name
record EventEnvelope(UUID eventId, String eventType, Instant occurredAt, String aggregateType,
                     UUID aggregateId, Object data) {}
public class OutboxRelay {
  public int relayBatch();   // claims ≤ batchSize rows SKIP LOCKED, sends synchronously (timeout), marks published;
                             // on failure: attempts+1, last_error, stop batch; updates pending gauge
}
```
Properties:
- `ledger.outbox.topic=ledger.events.v1`
- `ledger.outbox.batch-size=100`
- `ledger.outbox.send-timeout=5s`
- `ledger.outbox.retention=7d`

Producer settings: `acks=all`, `enable.idempotence=true`, String serializers.

- [x] **Step 1: Write the failing tests**
  - A transfer produces a `TransactionPosted` outbox row.
  - `relayBatch()` publishes it: a consumer on `ledger.events.v1` receives a
    record with key = the tx id, headers `event-id` and `event-type`, and an
    envelope whose `data.postings` sum to 0.
  - The row is marked published.
  - Running `relayBatch()` again publishes nothing new.
  - The relay is resilient: with the topic send failing (a
    `KafkaTemplate` stub bean with a failing future in a dedicated test
    context), the row gets `attempts=1` and `last_error` set, and stays
    unpublished.
  - `OutboxHousekeeping` deletes published rows older than the retention.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(events): transactional outbox relayed to kafka`

### Task 15: Scheduling, reconciliation job, housekeeping, metrics

**Files:**
- Create: `adapters/in/scheduling/LedgerJobs.java`,
  `application/housekeeping/HousekeepingService.java`, and a finalized
  `adapters/out/metrics/MicrometerLedgerMetrics.java`
- Test: `reconciliation/ReconciliationIT.java`, `api/MetricsIT.java`

Jobs, each gated by `ledger.jobs.enabled` (default true; the test profile sets
false so tests call jobs directly):

| Job | Schedule |
|---|---|
| Outbox relay | `fixedDelay` of `ledger.outbox.poll-interval=500ms` |
| Hold expiry | 5 s |
| Reconciliation | 5 min |
| Housekeeping | 1 h (idempotency keys older than 24 h, published outbox rows older than 7 d) |

Every job catches and logs exceptions so the scheduler keeps running.

- [x] **Step 1: Write the failing tests**
  - Reconciliation is clean after normal traffic.
  - After corrupting a customer balance in SQL (a direct `UPDATE accounts`,
    which is allowed because only postings are append-only), `reconcile()`
    reports a G1 mismatch and a G2 mismatch, and the gauge
    `ledger.reconciliation.mismatches` is ≥ 2. Undo the corruption in a
    `finally` block.
  - After a transfer, `ledger.transactions.posted{type=TRANSFER}` has
    incremented.
  - Housekeeping deletes old idempotency keys.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(ops): scheduled jobs, reconciliation and ledger metrics`

### Task 16: Observability and API docs

**Files:**
- Modify: `application.yml`
  - management server on port 8081, exposing `health,info,prometheus`, with
    liveness/readiness probes;
  - `logging.structured.format.console=ecs` under the `docker` profile;
  - tracing sampling probability 1.0 (local);
  - OTLP export disabled unless `OTEL_EXPORTER_OTLP_ENDPOINT` is set.
- Create: `adapters/in/web/OpenApiConfig.java`, which adds the bearer scheme,
  a global `Idempotency-Key` parameter description on POST operations, and
  info/contact.
- Test: `api/OperationalEndpointsIT.java`

- [x] **Step 1: Write the failing tests**
  - The management port's `/actuator/health/readiness` returns UP without a
    token.
  - `/actuator/prometheus` contains `ledger_transactions_posted_total`.
  - A problem response carries a non-blank `traceId`.
  - The OpenAPI JSON has a bearer security scheme and lists `/v1/transfers`.
- [x] **Step 2: Run them and see them FAIL.**
- [x] **Step 3: Implement.**
- [x] **Step 4: Run them and see them PASS.**
- [x] **Step 5: Commit** with `feat(ops): management port, structured logs, tracing and openapi`

### Task 17: Container and local environment

**Files:**
- `Dockerfile`:
  - Stage 1: `eclipse-temurin:25-jdk`, running `./gradlew bootJar -x test`.
  - Stage 2: extract the layers with `java -Djarmode=tools extract --layers`.
  - Stage 3: `eclipse-temurin:25-jre-alpine`, running as non-root user `ledger`,
    with a `HEALTHCHECK` on `:8081/actuator/health/readiness` via `wget` and
    `ENTRYPOINT java -XX:MaxRAMPercentage=75 -jar`.
- `.dockerignore`
- `docker-compose.yml`, with services: postgres, kafka (`apache/kafka` KRaft),
  mock-oauth2 (`ghcr.io/navikt/mock-oauth2-server`, `JSON_CONFIG` mapping
  `client_id` alice / bob to `scope=wallet` and `client_id` operator to
  `scope=ledger:operator`), ledger, prometheus, and grafana.
- `ops/prometheus.yml`
- `ops/grafana/provisioning/{datasources,dashboards}/*.yml` and
  `ops/grafana/dashboards/ledger.json`, with panels for:
  - request rate;
  - p95 latency;
  - transactions per type;
  - outbox pending;
  - reconciliation mismatches;
  - hold events.
- `scripts/demo.sh`, which gets tokens and runs an end-to-end flow with curl.

- [x] **Step 1:** Run `docker compose up -d --build` and wait until healthy.
- [x] **Step 2:** Run `scripts/demo.sh`. Expect:
  - accounts opened, a deposit, a transfer, a hold, a capture, and a reversal all
    succeed;
  - the final balances printed match the expected values;
  - the Kafka topic contains the events (checked with `kafka-console-consumer`
    inside the container).
- [x] **Step 3:** Confirm Prometheus scrapes the ledger target (UP) and the
  Grafana dashboard loads.
- [x] **Step 4: Commit** with `build: container image and local environment with observability stack`

### Task 18: Load test

**Files:** `k6/transfer-load.js`, `docs/load-test.md`

- [x] **Step 1:** Write the k6 script.
  - `setup` gets tokens, opens 50 accounts, and funds them.
  - The scenario runs a constant arrival rate of 200 transfers/s for 60 s with
    random pairs.
  - Thresholds: `http_req_failed < 1%` (422s are counted as expected via
    `responseCallback`) and `p(95) < 250ms`.
- [x] **Step 2:** Run it with `docker run --network … grafana/k6 run` against
  compose. Record the actual throughput, latency percentiles, and machine specs
  in `docs/load-test.md`. After the run, confirm reconciliation is clean via the
  log or metric.
- [x] **Step 3: Commit** with `perf: k6 transfer load test and results`

### Task 19: CI and supply chain

**Files:** `.github/workflows/ci.yml`, `.github/workflows/codeql.yml`,
`.github/dependabot.yml`

- `ci.yml` triggers on push and pull_request, runs on `ubuntu-latest`, and
  does:
  1. `actions/checkout`;
  2. `actions/setup-java` (temurin 25);
  3. `gradle/actions/setup-gradle`;
  4. `./gradlew check`;
  5. uploads the test and JaCoCo reports as artifacts;
  6. runs a `docker build` job.
- `codeql.yml` covers java-kotlin with manual build mode (`./gradlew compileJava`).
- Dependabot runs weekly for gradle, docker, and github-actions.

- [x] **Step 1:** Write the workflows. Validate the YAML syntax locally with
  `python -c "import yaml,sys;[yaml.safe_load(open(f)) for f in sys.argv[1:]]" …`.
- [x] **Step 2: Commit** with `ci: build, test, coverage, codeql and dependabot`

### Task 20: Documentation

**Files:** `README.md`, `README.pt-BR.md`, `docs/architecture.md` (Mermaid:
context, components, transfer sequence, hold state machine, outbox flow),
`docs/adr/0001…0006` (from spec §12, in Nygard format), `docs/runbook.md`
(alerts → actions: reconciliation mismatch, outbox backlog, hold expiry lag, DB
lock contention; common SQL), `docs/api-examples.md` (curl).

- [x] **Step 1:** Write the docs. Every command in the README must have actually
  been run in Tasks 17–18.
- [x] **Step 2:** Check that the links work (relative paths exist).
- [x] **Step 3: Commit** with `docs: readme (en/pt-br), architecture, adrs and runbook`
- [x] **Step 4: REVIEW ROUND 2 (final).**
  - An independent whole-branch reviewer (superpowers:requesting-code-review),
    plus the `security-review` skill.
  - Process the feedback with superpowers:receiving-code-review, fix it, and
    re-run `./gradlew check`.
- [x] **Step 5:** Apply superpowers:verification-before-completion:
  - a fresh `./gradlew clean check`;
  - `docker compose up --build` with the demo script;
  - report the evidence.
- [x] **Step 6:** Apply superpowers:finishing-a-development-branch.
