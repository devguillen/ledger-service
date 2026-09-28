package dev.guillen.ledger.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.application.reconciliation.ReconciliationService;
import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Hammers the real HTTP API from many threads. Correctness here comes from ordered row locks and
 * the transactional idempotency claim; these tests fail if either is removed.
 */
class ConcurrencyIT extends IntegrationTest {

  private static final int THREADS = 32;

  @Autowired ReconciliationService reconciliation;
  @Autowired HoldService holdService;
  @Autowired MutableClock clock;

  private final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
  private final String operator = TestJwts.operator();

  @AfterEach
  void shutDown() {
    pool.shutdownNow();
  }

  @Test
  void concurrentWithdrawalsNeverSpendTheSameMoneyTwice() throws Exception {
    String alice = TestJwts.wallet();
    UUID account = api().fundedAccount(alice, "BRL", 1_000);

    List<Api.Response> responses =
        concurrently(50, i -> api().withdraw(alice, account, 100, "BRL"));

    assertThat(statusCounts(responses))
        .containsExactlyInAnyOrderEntriesOf(Map.of(201, 10L, 422, 40L));
    assertThat(api().balance(alice, account)).isZero();
    assertThat(reconciliation.reconcile().mismatches()).isEmpty();
  }

  @Test
  void concurrentRetriesOfOneRequestHaveExactlyOneEffect() throws Exception {
    String alice = TestJwts.wallet();
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    var body =
        Map.of(
            "sourceAccountId", from, "destinationAccountId", to, "amount", 100, "currency", "BRL");

    List<Api.Response> responses =
        concurrently(30, i -> api().post("/v1/transfers", alice, "one-effect", body));

    assertThat(responses).extracting(Api.Response::status).containsOnly(201);
    assertThat(responses).extracting(Api.Response::id).containsOnly(responses.getFirst().id());
    assertThat(responses).filteredOn(r -> !r.replayed()).hasSize(1);
    assertThat(api().balance(alice, from)).isEqualTo(900);
  }

  @Test
  void aStormOfRandomTransfersConservesMoney() throws Exception {
    List<String> owners = new ArrayList<>();
    List<UUID> accounts = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      String owner = TestJwts.wallet();
      owners.add(owner);
      accounts.add(api().fundedAccount(owner, "BRL", 100_000));
    }
    Random random = new Random(7);
    int[][] plan = new int[400][3];
    for (int[] step : plan) {
      step[0] = random.nextInt(8);
      step[1] = (step[0] + 1 + random.nextInt(7)) % 8;
      step[2] = 1 + random.nextInt(5_000);
    }

    List<Api.Response> responses =
        concurrently(
            plan.length,
            i ->
                api()
                    .transfer(
                        owners.get(plan[i][0]),
                        accounts.get(plan[i][0]),
                        accounts.get(plan[i][1]),
                        plan[i][2],
                        "BRL"));

    assertThat(responses).extracting(Api.Response::status).isSubsetOf(201, 422);
    long total = 0;
    for (int i = 0; i < 8; i++) {
      total += api().balance(owners.get(i), accounts.get(i));
    }
    assertThat(total).isEqualTo(800_000);
    assertThat(reconciliation.reconcile().mismatches()).isEmpty();
  }

  @Test
  void opposingTransfersBetweenTheSameAccountsDoNotDeadlock() throws Exception {
    String alice = TestJwts.wallet();
    String bob = TestJwts.wallet();
    UUID a = api().fundedAccount(alice, "BRL", 10_000);
    UUID b = api().fundedAccount(bob, "BRL", 10_000);

    List<Api.Response> responses =
        concurrently(
            200,
            i ->
                i % 2 == 0
                    ? api().transfer(alice, a, b, 7, "BRL")
                    : api().transfer(bob, b, a, 5, "BRL"));

    assertThat(responses).extracting(Api.Response::status).containsOnly(201);
    assertThat(api().balance(alice, a) + api().balance(bob, b)).isEqualTo(20_000);
  }

  @Test
  void racingCapturesAndVoidsResolveToExactlyOneOutcome() throws Exception {
    String payer = TestJwts.wallet();
    UUID from = api().fundedAccount(payer, "BRL", 5_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    UUID hold = authorize(from, to, 1_000, 3_600).id();

    List<Api.Response> responses =
        concurrently(
            20,
            i ->
                i % 2 == 0
                    ? api()
                        .post("/v1/holds/" + hold + "/capture", operator, Map.of("amount", 1_000))
                    : api().post("/v1/holds/" + hold + "/void", operator, null));

    assertThat(responses).filteredOn(r -> r.status() == 200).hasSize(1);
    assertThat(responses)
        .filteredOn(r -> r.status() != 200)
        .extracting(Api.Response::code)
        .containsOnly("HOLD_NOT_ACTIVE");
    Api.Response account = api().get("/v1/accounts/" + from, payer);
    assertThat(account.number("heldAmount")).isZero();
    String outcome = api().get("/v1/holds/" + hold, operator).text("status");
    assertThat(account.number("balance")).isEqualTo(outcome.equals("CAPTURED") ? 4_000 : 5_000);
    assertThat(reconciliation.reconcile().mismatches()).isEmpty();
  }

  @Test
  void afterTheDeadlineOnlyTheSweeperCanEndAHoldHoweverTheCallsRace() throws Exception {
    String payer = TestJwts.wallet();
    UUID from = api().fundedAccount(payer, "BRL", 5_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    UUID hold = authorize(from, to, 1_000, 60).id();
    clock.advance(Duration.ofSeconds(61));

    List<Callable<Object>> tasks = new ArrayList<>();
    for (int i = 0; i < 15; i++) {
      switch (i % 3) {
        case 0 -> tasks.add(() -> holdService.expireDue(1_000));
        case 1 -> tasks.add(() -> api().post("/v1/holds/" + hold + "/void", operator, null));
        default ->
            tasks.add(
                () ->
                    api()
                        .post("/v1/holds/" + hold + "/capture", operator, Map.of("amount", 1_000)));
      }
    }
    List<Object> results = run(tasks);

    assertThat(results)
        .filteredOn(Api.Response.class::isInstance)
        .map(Api.Response.class::cast)
        .allSatisfy(
            response -> {
              assertThat(response.status()).isEqualTo(409);
              assertThat(response.code()).isEqualTo("HOLD_EXPIRED");
            });
    assertThat(api().get("/v1/holds/" + hold, operator).text("status")).isEqualTo("EXPIRED");
    Api.Response account = api().get("/v1/accounts/" + from, payer);
    assertThat(account.number("heldAmount")).isZero();
    assertThat(account.number("balance")).isEqualTo(5_000);
    assertThat(reconciliation.reconcile().mismatches()).isEmpty();
  }

  private Api.Response authorize(UUID from, UUID to, long amount, long ttlSeconds) {
    return api()
        .post(
            "/v1/holds",
            operator,
            Map.of(
                "accountId", from,
                "destinationAccountId", to,
                "amount", amount,
                "currency", "BRL",
                "expiresInSeconds", ttlSeconds));
  }

  private List<Api.Response> concurrently(int count, IntFunction<Api.Response> request)
      throws Exception {
    List<Callable<Api.Response>> tasks = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      int index = i;
      tasks.add(() -> request.apply(index));
    }
    return run(tasks);
  }

  /** Releases every task at once to maximise contention, then waits for all of them. */
  private <T> List<T> run(List<Callable<T>> tasks) throws Exception {
    var start = new CountDownLatch(1);
    List<Future<T>> futures = new ArrayList<>();
    for (Callable<T> task : tasks) {
      futures.add(
          pool.submit(
              () -> {
                start.await();
                return task.call();
              }));
    }
    start.countDown();
    List<T> results = new ArrayList<>();
    for (Future<T> future : futures) {
      results.add(future.get(60, TimeUnit.SECONDS));
    }
    return results;
  }

  private static Map<Integer, Long> statusCounts(List<Api.Response> responses) {
    return responses.stream()
        .collect(
            java.util.stream.Collectors.groupingBy(
                Api.Response::status, java.util.stream.Collectors.counting()));
  }
}
