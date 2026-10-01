package dev.guillen.ledger.persistence;

import static dev.guillen.ledger.domain.DomainAssertions.assertRejected;
import static dev.guillen.ledger.domain.Fixtures.ACTOR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.account.StatementEntry;
import dev.guillen.ledger.application.port.AccountRepository;
import dev.guillen.ledger.application.port.HoldRepository;
import dev.guillen.ledger.application.port.IdGenerator;
import dev.guillen.ledger.application.port.TransactionRepository;
import dev.guillen.ledger.application.port.TransactionRunner;
import dev.guillen.ledger.domain.Actor;
import dev.guillen.ledger.domain.CurrencyCode;
import dev.guillen.ledger.domain.ErrorCode;
import dev.guillen.ledger.domain.Money;
import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import dev.guillen.ledger.domain.hold.HoldStatus;
import dev.guillen.ledger.domain.transaction.Ledger;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.TransactionId;
import dev.guillen.ledger.domain.transaction.TransactionType;
import dev.guillen.ledger.support.IntegrationTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class JdbcRepositoriesIT extends IntegrationTest {

  private static final AccountId BRL_SETTLEMENT = CurrencyCode.BRL.settlementAccountId();

  @Autowired AccountRepository accounts;
  @Autowired TransactionRepository transactions;
  @Autowired HoldRepository holds;
  @Autowired TransactionRunner runner;
  @Autowired IdGenerator ids;
  @Autowired Clock clock;

  @Test
  void insertsAndFindsAnAccount() {
    Account account = Account.openCustomer(accountId(), "alice", CurrencyCode.EUR, clock.instant());

    accounts.insert(account);

    Account found = accounts.findById(account.id()).orElseThrow();
    assertThat(found.ownerId()).isEqualTo("alice");
    assertThat(found.currency()).isEqualTo(CurrencyCode.EUR);
    assertThat(found.balance()).isZero();
    assertThat(found.heldAmount()).isZero();
    assertThat(found.createdAt()).isEqualTo(account.createdAt());
    assertThat(accounts.findById(accountId())).isEmpty();
  }

  @Test
  void findsAnOwnersAccountsInIdOrderOnePageAtATime() {
    String owner = "owner-" + UUID.randomUUID();
    Account first = Account.openCustomer(accountId(), owner, CurrencyCode.BRL, clock.instant());
    Account second = Account.openCustomer(accountId(), owner, CurrencyCode.USD, clock.instant());
    Account third = Account.openCustomer(accountId(), owner, CurrencyCode.EUR, clock.instant());
    accounts.insert(third);
    accounts.insert(first);
    accounts.insert(second);

    assertThat(accounts.findByOwner(owner, null, 2))
        .extracting(Account::id)
        .containsExactly(first.id(), second.id());
    assertThat(accounts.findByOwner(owner, second.id(), 2))
        .extracting(Account::id)
        .containsExactly(third.id());
  }

  @Test
  void anOwnerListingNeverIncludesSystemAccounts() {
    assertThat(accounts.findByOwner("system", null, 10)).isEmpty();
  }

  @Test
  void findAllByIdsIgnoresUnknownIds() {
    Account account = openFunded(0);

    assertThat(accounts.findAllByIds(List.of(account.id(), accountId())))
        .extracting(Account::id)
        .containsExactly(account.id());
    assertThat(accounts.findAllByIds(List.of())).isEmpty();
  }

  @Test
  void lockAllReturnsExistingAccountsAndOmitsMissingOnes() {
    Account account = openFunded(0);
    AccountId missing = accountId();

    Map<AccountId, Account> locked =
        runner.inTransaction(() -> accounts.lockAll(List.of(missing, account.id())));

    assertThat(locked).containsOnlyKeys(account.id());
  }

  @Test
  void lockAllMakesAConcurrentLockerWaitUntilCommit() throws Exception {
    Account account = openFunded(0);
    var firstHasLock = new CountDownLatch(1);
    long[] firstReleasedAt = new long[1];

    CompletableFuture<Void> first =
        CompletableFuture.runAsync(
            () ->
                runner.inTransaction(
                    () -> {
                      accounts.lockAll(List.of(account.id()));
                      firstHasLock.countDown();
                      sleep(Duration.ofMillis(400));
                      firstReleasedAt[0] = System.nanoTime();
                      return null;
                    }));
    assertThat(firstHasLock.await(10, TimeUnit.SECONDS)).isTrue();

    long secondAcquiredAt =
        runner.inTransaction(
            () -> {
              accounts.lockAll(List.of(account.id()));
              return System.nanoTime();
            });
    first.get(10, TimeUnit.SECONDS);

    assertThat(secondAcquiredAt).isGreaterThan(firstReleasedAt[0]);
  }

  @Test
  void savesBalancesAndHeldAmounts() {
    Account account = openFunded(1_000);

    runner.inTransaction(
        () -> {
          Account locked = accounts.lockAll(List.of(account.id())).get(account.id());
          locked.placeHold(300);
          accounts.saveBalances(List.of(locked));
          locked.releaseHold(300);
          accounts.saveBalances(List.of(locked));
          return null;
        });

    Account reloaded = accounts.findById(account.id()).orElseThrow();
    assertThat(reloaded.balance()).isEqualTo(1_000);
    assertThat(reloaded.heldAmount()).isZero();
  }

  @Test
  void postedTransactionRoundTripsWithPostingsInOrder() {
    Account account = openFunded(0);

    LedgerTransaction deposit = deposit(account, 250, "payroll");

    assertThat(transactions.findById(deposit.id())).contains(deposit);
    assertThat(accounts.findById(account.id()).orElseThrow().balance()).isEqualTo(250);
    assertThat(transactions.findById(txId())).isEmpty();
  }

  @Test
  void findsTheReversalOfATransaction() {
    Account account = openFunded(0);
    LedgerTransaction deposit = deposit(account, 100, null);
    LedgerTransaction other = deposit(account, 50, null);

    LedgerTransaction reversal = reverse(deposit);

    assertThat(transactions.findReversalOf(deposit.id())).contains(reversal.id());
    assertThat(transactions.findReversalOf(other.id())).isEmpty();
    assertThat(transactions.findById(reversal.id()).orElseThrow().reverses())
        .isEqualTo(deposit.id());
  }

  @Test
  void aSecondReversalIsReportedAsAlreadyReversed() {
    Account account = openFunded(0);
    LedgerTransaction deposit = deposit(account, 100, null);
    deposit(account, 100, null);
    reverse(deposit);

    assertRejected(() -> reverse(deposit), ErrorCode.TRANSACTION_ALREADY_REVERSED);
    assertThat(accounts.findById(account.id()).orElseThrow().balance()).isEqualTo(100);
  }

  @Test
  void statementPagesNewestFirstWithRunningBalances() {
    Account account = openFunded(0);
    LedgerTransaction first = deposit(account, 100, "one");
    LedgerTransaction second = deposit(account, 200, "two");
    LedgerTransaction third = deposit(account, 300, "three");

    List<StatementEntry> page1 = transactions.findStatement(account.id(), null, 2);
    List<StatementEntry> page2 = transactions.findStatement(account.id(), page1.get(1).seq(), 2);

    assertThat(page1)
        .extracting(
            StatementEntry::transactionId, StatementEntry::amount, StatementEntry::balanceAfter)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(third.id(), 300L, 600L),
            org.assertj.core.groups.Tuple.tuple(second.id(), 200L, 300L));
    assertThat(page2)
        .extracting(
            StatementEntry::transactionId, StatementEntry::amount, StatementEntry::balanceAfter)
        .containsExactly(org.assertj.core.groups.Tuple.tuple(first.id(), 100L, 100L));
    assertThat(page2.getFirst().type()).isEqualTo(TransactionType.DEPOSIT);
    assertThat(page2.getFirst().description()).isEqualTo("one");
    assertThat(page2.getFirst().createdAt()).isEqualTo(first.createdAt());
  }

  @Test
  void holdRoundTripsThroughItsLifecycle() {
    Account payer = openFunded(1_000);
    Account merchant = openFunded(0);
    Hold hold = authorize(payer, merchant, 400, clock.instant());

    assertThat(holds.findById(hold.id()))
        .get()
        .satisfies(
            found -> {
              assertThat(found.status()).isEqualTo(HoldStatus.ACTIVE);
              assertThat(found.amount()).isEqualTo(400);
              assertThat(found.expiresAt()).isEqualTo(hold.expiresAt());
              assertThat(found.destinationAccountId()).isEqualTo(merchant.id());
              assertThat(found.authorizedBy()).isEqualTo(ACTOR);
              assertThat(found.closedBy()).isNull();
            });

    Actor capturer = new Actor("capturer");
    runner.inTransaction(
        () -> {
          Hold locked = holds.lockById(hold.id()).orElseThrow();
          Map<AccountId, Account> locks = accounts.lockAll(List.of(payer.id(), merchant.id()));
          TransactionId captureId = txId();
          LedgerTransaction capture =
              locked.capture(
                  capturer,
                  150,
                  captureId,
                  locks.get(payer.id()),
                  locks.get(merchant.id()),
                  clock.instant());
          var entries = Ledger.post(capture, locks);
          accounts.saveBalances(locks.values());
          transactions.insert(capture, entries);
          holds.update(locked);
          return null;
        });

    Hold captured = holds.findById(hold.id()).orElseThrow();
    assertThat(captured.status()).isEqualTo(HoldStatus.CAPTURED);
    assertThat(captured.capturedAmount()).isEqualTo(150);
    assertThat(captured.captureTransactionId()).isNotNull();
    assertThat(captured.authorizedBy()).isEqualTo(ACTOR);
    assertThat(captured.closedBy()).isEqualTo(capturer);
    assertThat(transactions.findById(captured.captureTransactionId()).orElseThrow().initiatedBy())
        .isEqualTo(capturer);
    assertThat(accounts.findById(payer.id()).orElseThrow().heldAmount()).isZero();
    assertThat(holds.findById(new HoldId(UUID.randomUUID()))).isEmpty();
  }

  @Test
  void expirySweepSkipsHoldsLockedByAnotherTransaction() throws Exception {
    Account payer = openFunded(1_000);
    Account merchant = openFunded(0);
    Instant twoHoursAgo = clock.instant().minus(Duration.ofHours(2));
    Hold busy = authorize(payer, merchant, 100, twoHoursAgo);
    Hold free = authorize(payer, merchant, 100, twoHoursAgo);
    Hold notDue = authorize(payer, merchant, 100, clock.instant());
    var busyLocked = new CountDownLatch(1);
    var release = new CountDownLatch(1);

    CompletableFuture<Void> other =
        CompletableFuture.runAsync(
            () ->
                runner.inTransaction(
                    () -> {
                      holds.lockById(busy.id());
                      busyLocked.countDown();
                      await(release);
                      return null;
                    }));
    assertThat(busyLocked.await(10, TimeUnit.SECONDS)).isTrue();

    List<HoldId> due =
        runner.inTransaction(
            () -> holds.lockDueForExpiry(clock.instant(), 1_000).stream().map(Hold::id).toList());
    release.countDown();
    other.get(10, TimeUnit.SECONDS);

    assertThat(due).contains(free.id()).doesNotContain(busy.id(), notDue.id());
  }

  private Account openFunded(long amount) {
    Account account =
        Account.openCustomer(
            accountId(), "owner-" + UUID.randomUUID(), CurrencyCode.BRL, clock.instant());
    accounts.insert(account);
    if (amount > 0) {
      deposit(account, amount, "seed");
    }
    return account;
  }

  private LedgerTransaction deposit(Account account, long amount, String description) {
    return runner.inTransaction(
        () -> {
          Map<AccountId, Account> locked = accounts.lockAll(List.of(BRL_SETTLEMENT, account.id()));
          LedgerTransaction tx =
              LedgerTransaction.deposit(
                  txId(),
                  ACTOR,
                  locked.get(BRL_SETTLEMENT),
                  locked.get(account.id()),
                  new Money(amount, CurrencyCode.BRL),
                  description,
                  clock.instant());
          post(tx, locked);
          return tx;
        });
  }

  private LedgerTransaction reverse(LedgerTransaction original) {
    return runner.inTransaction(
        () -> {
          Map<AccountId, Account> locked = accounts.lockAll(original.accountIds());
          LedgerTransaction reversal =
              original.reverse(txId(), ACTOR, "test reversal", clock.instant());
          post(reversal, locked);
          return reversal;
        });
  }

  private Hold authorize(Account payer, Account merchant, long amount, Instant at) {
    return runner.inTransaction(
        () -> {
          Map<AccountId, Account> locked = accounts.lockAll(List.of(payer.id(), merchant.id()));
          Hold hold =
              Hold.authorize(
                  new HoldId(ids.next()),
                  ACTOR,
                  locked.get(payer.id()),
                  locked.get(merchant.id()),
                  new Money(amount, CurrencyCode.BRL),
                  Duration.ofMinutes(1),
                  at);
          accounts.saveBalances(locked.values());
          holds.insert(hold);
          return hold;
        });
  }

  private void post(LedgerTransaction tx, Map<AccountId, Account> locked) {
    var entries = Ledger.post(tx, locked);
    accounts.saveBalances(locked.values());
    transactions.insert(tx, entries);
  }

  private AccountId accountId() {
    return new AccountId(ids.next());
  }

  private TransactionId txId() {
    return new TransactionId(ids.next());
  }

  private static void sleep(Duration duration) {
    try {
      Thread.sleep(duration);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("timed out waiting for latch");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
