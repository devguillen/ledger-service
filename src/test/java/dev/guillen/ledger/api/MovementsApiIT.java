package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

class MovementsApiIT extends IntegrationTest {

  private static final String BRL_SETTLEMENT = "00000000-0000-7000-8000-000000000986";

  @Autowired JdbcClient jdbc;
  @Autowired MeterRegistry meters;

  private final String alice = TestJwts.wallet();
  private final String bob = TestJwts.wallet();

  @Test
  void operatorDepositCreditsTheCustomerAgainstSettlement() {
    UUID account = api().openAccount(alice, "BRL").id();

    Api.Response deposit = api().deposit(account, 10_000, "BRL");

    assertThat(deposit.status()).isEqualTo(201);
    assertThat(deposit.headers().getLocation()).hasPath("/v1/transactions/" + deposit.id());
    assertThat(deposit.text("type")).isEqualTo("DEPOSIT");
    assertThat(deposit.text("currency")).isEqualTo("BRL");
    assertThat(postings(deposit))
        .containsExactly(
            Map.entry(BRL_SETTLEMENT, -10_000L), Map.entry(account.toString(), 10_000L));
    assertThat(api().balance(alice, account)).isEqualTo(10_000);
  }

  @Test
  void transferMovesMoneyBetweenCustomers() {
    UUID from = api().fundedAccount(alice, "BRL", 10_000);
    UUID to = api().openAccount(bob, "BRL").id();

    Api.Response transfer = api().transfer(alice, from, to, 2_500, "BRL");

    assertThat(transfer.status()).isEqualTo(201);
    assertThat(transfer.text("type")).isEqualTo("TRANSFER");
    assertThat(postings(transfer))
        .containsExactly(Map.entry(from.toString(), -2_500L), Map.entry(to.toString(), 2_500L));
    assertThat(api().balance(alice, from)).isEqualTo(7_500);
    assertThat(api().balance(bob, to)).isEqualTo(2_500);
  }

  @Test
  void transferBeyondTheAvailableBalanceIsRejectedAndMovesNothing() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();

    Api.Response transfer = api().transfer(alice, from, to, 1_001, "BRL");

    assertThat(transfer.status()).isEqualTo(422);
    assertThat(transfer.code()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
    assertThat(api().balance(bob, to)).isZero();
  }

  @Test
  void customersCannotMoveMoneyOutOfSomeoneElsesAccount() {
    UUID victim = api().fundedAccount(alice, "BRL", 1_000);
    UUID thief = api().openAccount(bob, "BRL").id();

    Api.Response transfer = api().transfer(bob, victim, thief, 500, "BRL");
    Api.Response withdrawal = api().withdraw(bob, victim, 500, "BRL");

    assertThat(transfer.status()).isEqualTo(404);
    assertThat(transfer.code()).isEqualTo("ACCOUNT_NOT_FOUND");
    assertThat(withdrawal.status()).isEqualTo(404);
    assertThat(api().balance(alice, victim)).isEqualTo(1_000);
  }

  @Test
  void transferToTheSameAccountIsRejected() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);

    Api.Response transfer = api().transfer(alice, account, account, 1, "BRL");

    assertThat(transfer.status()).isEqualTo(422);
    assertThat(transfer.code()).isEqualTo("SAME_ACCOUNT");
  }

  @Test
  void transferToASystemAccountIsRejected() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);

    Api.Response transfer =
        api().transfer(alice, account, UUID.fromString(BRL_SETTLEMENT), 1, "BRL");

    assertThat(transfer.status()).isEqualTo(422);
    assertThat(transfer.code()).isEqualTo("INVALID_ACCOUNT_TYPE");
  }

  @Test
  void transferToAnUnknownAccountIsNotFound() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);

    Api.Response transfer = api().transfer(alice, account, UUID.randomUUID(), 1, "BRL");

    assertThat(transfer.status()).isEqualTo(404);
    assertThat(transfer.code()).isEqualTo("ACCOUNT_NOT_FOUND");
  }

  @Test
  void transferAcrossCurrenciesIsRejected() {
    UUID reais = api().fundedAccount(alice, "BRL", 1_000);
    UUID dollars = api().openAccount(bob, "USD").id();

    Api.Response transfer = api().transfer(alice, reais, dollars, 1, "BRL");

    assertThat(transfer.status()).isEqualTo(422);
    assertThat(transfer.code()).isEqualTo("CURRENCY_MISMATCH");
    // The destination belongs to someone else: say nothing about it.
    assertThat(transfer.text("detail")).doesNotContain("USD").doesNotContain(dollars.toString());
  }

  @Test
  void requestCurrencyMustMatchTheAccounts() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();

    Api.Response transfer = api().transfer(alice, from, to, 1, "USD");

    assertThat(transfer.status()).isEqualTo(422);
    assertThat(transfer.code()).isEqualTo("CURRENCY_MISMATCH");
  }

  @Test
  void withdrawalDebitsTheCustomerIntoSettlement() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);

    Api.Response withdrawal = api().withdraw(alice, account, 400, "BRL");

    assertThat(withdrawal.status()).isEqualTo(201);
    assertThat(withdrawal.text("type")).isEqualTo("WITHDRAWAL");
    assertThat(postings(withdrawal))
        .containsExactly(Map.entry(account.toString(), -400L), Map.entry(BRL_SETTLEMENT, 400L));
    assertThat(api().balance(alice, account)).isEqualTo(600);
  }

  @Test
  void retriedTransferMovesMoneyOnlyOnce() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    var body =
        Map.of(
            "sourceAccountId", from, "destinationAccountId", to, "amount", 300, "currency", "BRL");

    Api.Response first = api().post("/v1/transfers", alice, "pay-rent", body);
    Api.Response retry = api().post("/v1/transfers", alice, "pay-rent", body);

    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.replayed()).isTrue();
    assertThat(retry.id()).isEqualTo(first.id());
    assertThat(retry.body()).as("a replay returns the original response").isEqualTo(first.body());
    assertThat(api().balance(alice, from)).isEqualTo(700);
  }

  @Test
  void reusingAKeyOnAnotherEndpointWithTheSameBodyIsRejected() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);
    String operator = TestJwts.operator();
    var body = Map.of("accountId", account, "amount", 100, "currency", "BRL");
    api().post("/v1/deposits", operator, "same-key", body);

    Api.Response withdrawal = api().post("/v1/withdrawals", operator, "same-key", body);

    assertThat(withdrawal.status()).isEqualTo(422);
    assertThat(withdrawal.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(api().balance(alice, account)).isEqualTo(1_100);
  }

  @Test
  void aRejectedRequestLeavesNoKeySoItCanBeRetriedLater() {
    UUID from = api().openAccount(alice, "BRL").id();
    UUID to = api().openAccount(bob, "BRL").id();
    var body =
        Map.of(
            "sourceAccountId", from, "destinationAccountId", to, "amount", 500, "currency", "BRL");

    Api.Response tooEarly = api().post("/v1/transfers", alice, "retry-me", body);
    api().deposit(from, 1_000, "BRL");
    Api.Response retry = api().post("/v1/transfers", alice, "retry-me", body);

    assertThat(tooEarly.code()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.replayed()).isFalse();
    assertThat(api().balance(bob, to)).isEqualTo(500);
  }

  @Test
  void committedTransfersAreCountedOnceAndReplaysAreNot() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    double before = transfersPosted();
    var body =
        Map.of("sourceAccountId", from, "destinationAccountId", to, "amount", 1, "currency", "BRL");

    api().post("/v1/transfers", alice, "count-me", body);
    api().post("/v1/transfers", alice, "count-me", body);

    assertThat(transfersPosted() - before).isEqualTo(1.0);
  }

  @Test
  void aPostedTransactionIsRecordedInTheOutbox() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();

    UUID transfer = api().transfer(alice, from, to, 250, "BRL").id();

    List<String> rows =
        jdbc.sql(
                "SELECT event_type || ':' || (SELECT sum((p->>'amount')::bigint) "
                    + "FROM jsonb_array_elements(payload->'postings') p) || ':' || "
                    + "jsonb_array_length(payload->'postings') "
                    + "FROM outbox_events WHERE aggregate_id = ?")
            .param(transfer)
            .query(String.class)
            .list();
    assertThat(rows).containsExactly("TransactionPosted:0:2");
  }

  private double transfersPosted() {
    var counter = meters.find("ledger.transactions.posted").tag("type", "TRANSFER").counter();
    return counter == null ? 0 : counter.count();
  }

  private static List<Map.Entry<String, Long>> postings(Api.Response response) {
    return response
        .body()
        .get("postings")
        .valueStream()
        .map((JsonNode p) -> Map.entry(p.get("accountId").asString(), p.get("amount").asLong()))
        .toList();
  }
}
