package dev.guillen.ledger.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** With jobs enabled, the service publishes events and releases expired holds on its own. */
@TestPropertySource(
    properties = {
      "ledger.jobs.enabled=true",
      "ledger.outbox.poll-interval=100ms",
      "ledger.jobs.hold-expiry-interval=100ms"
    })
@DirtiesContext
class ScheduledJobsIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;
  @Autowired MutableClock clock;

  @Test
  void outboxEventsArePublishedWithoutManualIntervention() {
    UUID account = api().openAccount(TestJwts.wallet(), "BRL").id();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () ->
                assertThat(
                        jdbc.sql(
                                "SELECT count(*) FROM outbox_events "
                                    + "WHERE aggregate_id = ? AND published_at IS NOT NULL")
                            .param(account)
                            .query(Long.class)
                            .single())
                    .isEqualTo(1));
  }

  @Test
  void expiredHoldsAreReleasedWithoutManualIntervention() {
    String payer = TestJwts.wallet();
    UUID from = api().fundedAccount(payer, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    String operator = TestJwts.operator();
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
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              Api.Response state = api().get("/v1/holds/" + hold, operator);
              assertThat(state.text("status")).isEqualTo("EXPIRED");
            });
    assertThat(api().get("/v1/accounts/" + from, payer).number("availableBalance"))
        .isEqualTo(1_000);
  }
}
