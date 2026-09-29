package dev.guillen.ledger.adapters.out.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** A stuck event relay must not starve the other jobs: holds still expire on time. */
@TestPropertySource(
    properties = {
      "ledger.jobs.enabled=true",
      "ledger.outbox.poll-interval=100ms",
      "ledger.jobs.hold-expiry-interval=200ms"
    })
@Import(SchedulerIsolationIT.HangingBroker.class)
@DirtiesContext
class SchedulerIsolationIT extends IntegrationTest {

  @TestConfiguration(proxyBeanMethods = false)
  static class HangingBroker {

    /** Every send blocks as if the broker never answered. */
    @Bean
    @Primary
    EventSender hangingSender() {
      return record -> {
        try {
          Thread.sleep(Duration.ofMinutes(5));
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        return CompletableFuture.failedFuture(new IllegalStateException("broker hung"));
      };
    }
  }

  @Autowired MutableClock clock;

  @Test
  void holdsExpireWhileTheRelayIsStuck() {
    String payer = TestJwts.wallet();
    String operator = TestJwts.operator();
    UUID from = api().fundedAccount(payer, "BRL", 1_000); // leaves events for the relay to hang on
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    UUID hold =
        api()
            .post(
                "/v1/holds",
                operator,
                Map.of(
                    "accountId",
                    from,
                    "destinationAccountId",
                    to,
                    "amount",
                    400,
                    "currency",
                    "BRL",
                    "expiresInSeconds",
                    60))
            .id();

    clock.advance(Duration.ofSeconds(61));

    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> {
              Api.Response state = api().get("/v1/holds/" + hold, operator);
              assertThat(state.text("status")).isEqualTo("EXPIRED");
            });
  }
}
