package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;

import dev.guillen.ledger.application.hold.HoldService;
import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.Contract;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.MutableClock;
import dev.guillen.ledger.support.TestJwts;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Real responses, for every operation and the states its resources go through, conform to the
 * published contract ({@code docs/openapi.json}). {@code OpenApiContractIT} pins the contract to
 * the code that generates it; this test pins it to what the service actually sends.
 */
class ContractConformanceIT extends IntegrationTest {

  @Autowired HoldService holdService;
  @Autowired MutableClock clock;

  private final String alice = TestJwts.wallet();
  private final String operator = TestJwts.operator();

  @Test
  void accountsAndStatements() {
    Api.Response opened = api().openAccount(alice, "BRL");
    Contract.assertConforms(POST, "/v1/accounts", opened);
    UUID account = opened.id();
    api().openAccount(alice, "USD");
    api().deposit(account, 1_000, "BRL");
    api().withdraw(alice, account, 100, "BRL");

    Contract.assertConforms(GET, "/v1/accounts/{id}", api().get("/v1/accounts/" + account, alice));
    Api.Response firstPage = api().get("/v1/accounts?limit=1", alice);
    Contract.assertConforms(GET, "/v1/accounts", firstPage);
    Contract.assertConforms(
        GET,
        "/v1/accounts",
        api().get("/v1/accounts?limit=1&cursor=" + firstPage.text("nextCursor"), alice));
    Api.Response statement = api().get("/v1/accounts/" + account + "/entries?limit=1", alice);
    Contract.assertConforms(GET, "/v1/accounts/{id}/entries", statement);
    Contract.assertConforms(
        GET,
        "/v1/accounts/{id}/entries",
        api()
            .get(
                "/v1/accounts/"
                    + account
                    + "/entries?limit=5&cursor="
                    + statement.text("nextCursor"),
                alice));
  }

  @Test
  void moneyMovementsAsCustomerAndOperator() {
    UUID from = api().openAccount(alice, "BRL").id();
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();

    Api.Response deposit =
        api()
            .post(
                "/v1/deposits",
                operator,
                Map.of("accountId", from, "amount", 1_000, "currency", "BRL"));
    Contract.assertConforms(POST, "/v1/deposits", deposit);
    Api.Response transfer =
        api()
            .post(
                "/v1/transfers",
                alice,
                Map.of(
                    "sourceAccountId",
                    from,
                    "destinationAccountId",
                    to,
                    "amount",
                    100,
                    "currency",
                    "BRL",
                    "description",
                    "rent"));
    Contract.assertConforms(POST, "/v1/transfers", transfer);
    Map<String, Object> retried =
        Map.of("sourceAccountId", from, "destinationAccountId", to, "amount", 1, "currency", "BRL");
    api().post("/v1/transfers", alice, "retried-transfer", retried);
    Api.Response replay = api().post("/v1/transfers", alice, "retried-transfer", retried);
    assertThat(replay.replayed()).isTrue();
    Contract.assertConforms(POST, "/v1/transfers", replay);
    Contract.assertConforms(POST, "/v1/withdrawals", api().withdraw(alice, from, 50, "BRL"));

    String path = "/v1/transactions/" + transfer.id();
    Contract.assertConforms(GET, "/v1/transactions/{id}", api().get(path, alice));
    Contract.assertConforms(GET, "/v1/transactions/{id}", api().get(path, operator));

    Api.Response reversal =
        api().post(path + "/reversal", operator, Map.of("reason", "duplicate charge"));
    Contract.assertConforms(POST, "/v1/transactions/{id}/reversal", reversal);
    Contract.assertConforms(GET, "/v1/transactions/{id}", api().get(path, operator));
    Contract.assertConforms(
        GET, "/v1/transactions/{id}", api().get("/v1/transactions/" + reversal.id(), alice));
  }

  @Test
  void holdsInEveryState() {
    UUID from = api().fundedAccount(alice, "BRL", 5_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();

    Api.Response captured = authorize(from, to, 3_600);
    Contract.assertConforms(POST, "/v1/holds", captured);
    Contract.assertConforms(
        GET, "/v1/holds/{id}", api().get("/v1/holds/" + captured.id(), operator));
    Contract.assertConforms(
        POST,
        "/v1/holds/{id}/capture",
        api().post("/v1/holds/" + captured.id() + "/capture", operator, Map.of("amount", 400)));

    UUID voided = authorize(from, to, 3_600).id();
    Contract.assertConforms(
        POST, "/v1/holds/{id}/void", api().post("/v1/holds/" + voided + "/void", operator, null));

    UUID expired = authorize(from, to, 60).id();
    clock.advance(Duration.ofSeconds(61));
    holdService.expireDue(1_000);
    Contract.assertConforms(GET, "/v1/holds/{id}", api().get("/v1/holds/" + expired, operator));
  }

  @Test
  void problemResponses() {
    UUID from = api().fundedAccount(alice, "BRL", 100);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();

    Contract.assertConforms(
        POST, "/v1/transfers", api().post("/v1/transfers", alice, Map.of("amount", 1)));
    Contract.assertConforms(GET, "/v1/accounts", api().get("/v1/accounts", null));
    Contract.assertConforms(
        POST,
        "/v1/deposits",
        api()
            .post(
                "/v1/deposits", alice, Map.of("accountId", from, "amount", 1, "currency", "BRL")));
    Contract.assertConforms(
        GET, "/v1/accounts/{id}", api().get("/v1/accounts/" + UUID.randomUUID(), alice));
    Contract.assertConforms(POST, "/v1/transfers", api().transfer(alice, from, to, 101, "BRL"));
    Contract.assertConforms(
        POST, "/v1/transfers", api().post("/v1/transfers", alice, " ".repeat(70_000) + "{}"));

    UUID hold = authorize(api().fundedAccount(alice, "BRL", 5_000), to, 3_600).id();
    api().post("/v1/holds/" + hold + "/void", operator, null);
    Contract.assertConforms(
        POST,
        "/v1/holds/{id}/capture",
        api().post("/v1/holds/" + hold + "/capture", operator, Map.of("amount", 1)));
  }

  private Api.Response authorize(UUID from, UUID to, long ttlSeconds) {
    return api()
        .post(
            "/v1/holds",
            operator,
            Map.of(
                "accountId", from,
                "destinationAccountId", to,
                "amount", 1_000,
                "currency", "BRL",
                "expiresInSeconds", ttlSeconds));
  }
}
