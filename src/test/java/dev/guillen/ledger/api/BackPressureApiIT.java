package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.Contract;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A request must not wait forever behind a lock someone else holds: it fails fast with a retryable
 * 503, and the retry (same Idempotency-Key) succeeds once the lock is gone.
 */
class BackPressureApiIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate transactions;

  @Test
  void aRequestBlockedByAHeldLockFailsFastWithARetryable503() throws Exception {
    String alice = TestJwts.wallet();
    UUID account = api().fundedAccount(alice, "BRL", 1_000);
    var locked = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    // The holder runs on a thread of its own, not on the common pool: the JDK HttpClient behind
    // api() completes responses on that pool, which has a single worker on a 2-CPU machine such as
    // CI. Parked there, the holder would delay the very 503 this test times.
    CompletableFuture<Void> holder =
        CompletableFuture.runAsync(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      jdbc.sql("SELECT id FROM accounts WHERE id = ? FOR UPDATE")
                          .param(account)
                          .query(UUID.class)
                          .single();
                      locked.countDown();
                      await(release);
                    }),
            Thread.ofPlatform().name("lock-holder")::start);
    assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
    var body = Map.of("accountId", account, "amount", 100, "currency", "BRL");

    long started = System.nanoTime();
    Api.Response blocked = api().post("/v1/withdrawals", alice, "retry-after-lock", body);
    Duration waited = Duration.ofNanos(System.nanoTime() - started);
    release.countDown();
    holder.get(10, TimeUnit.SECONDS);

    assertThat(blocked.status()).isEqualTo(503);
    assertThat(blocked.code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
    assertThat(blocked.headers().getFirst("Retry-After")).isEqualTo("1");
    Contract.assertConforms(HttpMethod.POST, "/v1/withdrawals", blocked);
    assertThat(waited).isLessThan(Duration.ofSeconds(8));

    Api.Response retry = api().post("/v1/withdrawals", alice, "retry-after-lock", body);

    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.replayed()).isFalse();
    assertThat(api().balance(alice, account)).isEqualTo(900);
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
