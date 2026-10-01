package dev.guillen.ledger.domain;

import static dev.guillen.ledger.domain.Fixtures.ACTOR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.domain.account.Account;
import dev.guillen.ledger.domain.account.AccountId;
import dev.guillen.ledger.domain.hold.Hold;
import dev.guillen.ledger.domain.hold.HoldId;
import dev.guillen.ledger.domain.hold.HoldStatus;
import dev.guillen.ledger.domain.transaction.Ledger;
import dev.guillen.ledger.domain.transaction.LedgerTransaction;
import dev.guillen.ledger.domain.transaction.Posting;
import dev.guillen.ledger.domain.transaction.TransactionId;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Drives the domain with random operation sequences and checks, after every step, the invariants
 * the whole system relies on. A {@link LedgerException} is a legitimate business rejection; any
 * other exception is a bug.
 */
class LedgerInvariantsProperties {

  private static final int CUSTOMERS = 4;
  private static final Duration HOLD_TTL = Duration.ofHours(1);

  sealed interface Action
      permits Deposit, Withdraw, Transfer, Authorize, Capture, VoidHold, Reverse, TimePasses {}

  record Deposit(int account, long amount) implements Action {}

  record Withdraw(int account, long amount) implements Action {}

  record Transfer(int from, int to, long amount) implements Action {}

  record Authorize(int from, int to, long amount) implements Action {}

  record Capture(int hold, long amount) implements Action {}

  record VoidHold(int hold) implements Action {}

  record Reverse(int transaction) implements Action {}

  record TimePasses(int minutes) implements Action {}

  @Property(tries = 1_000)
  void everyOperationSequencePreservesTheLedgerInvariants(
      @ForAll("operationSequences") List<Action> actions) {
    var world = new World();
    for (Action action : actions) {
      try {
        world.apply(action);
      } catch (LedgerException rejected) {
        // Business rules said no; the state must still be consistent.
      }
      world.assertInvariants();
    }
  }

  @Provide
  Arbitrary<List<Action>> operationSequences() {
    Arbitrary<Integer> account = Arbitraries.integers().between(0, CUSTOMERS - 1);
    Arbitrary<Long> amount = Arbitraries.longs().between(1, 10_000);
    Arbitrary<Integer> index = Arbitraries.integers().between(0, 1_000);
    Arbitrary<Action> action =
        Arbitraries.oneOf(
            Combinators.combine(account, amount).as(Deposit::new),
            Combinators.combine(account, amount).as(Withdraw::new),
            Combinators.combine(account, account, amount).as(Transfer::new),
            Combinators.combine(account, account, amount).as(Authorize::new),
            Combinators.combine(index, amount).as(Capture::new),
            index.map(VoidHold::new),
            index.map(Reverse::new),
            Arbitraries.integers().between(1, 90).map(TimePasses::new));
    return action.list().ofMinSize(1).ofMaxSize(60);
  }

  /** An in-memory stand-in for the database, following the application's rules. */
  private static final class World {

    private final Account settlement = Fixtures.settlement(CurrencyCode.BRL);
    private final List<Account> customers = new ArrayList<>();
    private final Map<AccountId, Account> accounts = new LinkedHashMap<>();
    private final List<LedgerTransaction> journal = new ArrayList<>();
    private final Set<TransactionId> reversed = new HashSet<>();
    private final List<Hold> holds = new ArrayList<>();
    private Instant now = Fixtures.NOW;

    World() {
      accounts.put(settlement.id(), settlement);
      for (int i = 0; i < CUSTOMERS; i++) {
        Account customer = Fixtures.customer("owner-" + i, CurrencyCode.BRL, 0, 0);
        customers.add(customer);
        accounts.put(customer.id(), customer);
      }
    }

    void apply(Action action) {
      now = now.plusSeconds(1);
      switch (action) {
        case Deposit(int i, long amount) ->
            post(
                LedgerTransaction.deposit(
                    newTxId(), ACTOR, settlement, customers.get(i), money(amount), null, now));
        case Withdraw(int i, long amount) ->
            post(
                LedgerTransaction.withdrawal(
                    newTxId(), ACTOR, customers.get(i), settlement, money(amount), null, now));
        case Transfer(int from, int to, long amount) ->
            post(
                LedgerTransaction.transfer(
                    newTxId(),
                    ACTOR,
                    customers.get(from),
                    customers.get(to),
                    money(amount),
                    null,
                    now));
        case Authorize(int from, int to, long amount) ->
            holds.add(
                Hold.authorize(
                    new HoldId(UUID.randomUUID()),
                    ACTOR,
                    customers.get(from),
                    customers.get(to),
                    money(amount),
                    HOLD_TTL,
                    now));
        case Capture(int index, long amount) -> {
          if (!holds.isEmpty()) {
            Hold hold = holds.get(index % holds.size());
            post(
                hold.capture(
                    ACTOR,
                    amount,
                    newTxId(),
                    accounts.get(hold.accountId()),
                    accounts.get(hold.destinationAccountId()),
                    now));
          }
        }
        case VoidHold(int index) -> {
          if (!holds.isEmpty()) {
            Hold hold = holds.get(index % holds.size());
            hold.voidHold(ACTOR, accounts.get(hold.accountId()), now);
          }
        }
        case Reverse(int index) -> {
          if (!journal.isEmpty()) {
            LedgerTransaction original = journal.get(index % journal.size());
            if (reversed.contains(original.id())) {
              throw new LedgerException(ErrorCode.TRANSACTION_ALREADY_REVERSED, "already reversed");
            }
            post(original.reverse(newTxId(), ACTOR, "property test", now));
            reversed.add(original.id());
          }
        }
        case TimePasses(int minutes) -> {
          now = now.plus(Duration.ofMinutes(minutes));
          for (Hold hold : holds) {
            if (hold.status() == HoldStatus.ACTIVE && hold.isExpiredAt(now)) {
              hold.expire(accounts.get(hold.accountId()), now);
            }
          }
        }
      }
    }

    void assertInvariants() {
      long total = 0;
      Map<AccountId, Long> posted = new LinkedHashMap<>();
      for (LedgerTransaction tx : journal) {
        assertThat(tx.postings().stream().mapToLong(Posting::amount).sum())
            .as("T1: transaction %s sums to zero", tx.id())
            .isZero();
        for (Posting posting : tx.postings()) {
          posted.merge(posting.accountId(), posting.amount(), Long::sum);
        }
      }
      for (Account account : accounts.values()) {
        total += account.balance();
        assertThat(account.balance())
            .as("G1: balance of %s equals the sum of its postings", account.id())
            .isEqualTo(posted.getOrDefault(account.id(), 0L));
      }
      assertThat(total).as("G2: money is conserved").isZero();

      for (Account customer : customers) {
        assertThat(customer.balance()).as("G3: customer balance").isNotNegative();
        assertThat(customer.availableBalance()).as("G3: customer available").isNotNegative();
        long activeHolds =
            holds.stream()
                .filter(h -> h.status() == HoldStatus.ACTIVE)
                .filter(h -> h.accountId().equals(customer.id()))
                .mapToLong(Hold::amount)
                .sum();
        assertThat(customer.heldAmount()).as("H1: held equals active holds").isEqualTo(activeHolds);
      }
    }

    private void post(LedgerTransaction tx) {
      Ledger.post(tx, accounts);
      journal.add(tx);
    }

    private static TransactionId newTxId() {
      return new TransactionId(UUID.randomUUID());
    }

    private static Money money(long amount) {
      return new Money(amount, CurrencyCode.BRL);
    }
  }
}
