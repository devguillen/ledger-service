package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class TransactionsApiIT extends IntegrationTest {

  private final String alice = TestJwts.wallet();
  private final String bob = TestJwts.wallet();
  private final String operator = TestJwts.operator();

  @Test
  void bothPartiesAndOperatorsCanReadATransferButNobodyElse() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    UUID transfer = api().transfer(alice, from, to, 300, "BRL").id();
    String path = "/v1/transactions/" + transfer;

    Api.Response asPayer = api().get(path, alice);

    assertThat(asPayer.status()).isEqualTo(200);
    assertThat(asPayer.id()).isEqualTo(transfer);
    assertThat(asPayer.text("type")).isEqualTo("TRANSFER");
    assertThat(asPayer.text("reversedByTransactionId")).isNull();
    assertThat(api().get(path, bob).status()).isEqualTo(200);
    assertThat(api().get(path, operator).status()).isEqualTo(200);
    Api.Response asStranger = api().get(path, TestJwts.wallet());
    assertThat(asStranger.status()).isEqualTo(404);
    assertThat(asStranger.code()).isEqualTo("TRANSACTION_NOT_FOUND");
  }

  @Test
  void unknownTransactionIsNotFound() {
    Api.Response get = api().get("/v1/transactions/" + UUID.randomUUID(), operator);
    Api.Response reverse = reverse(UUID.randomUUID(), "typo");

    assertThat(get.status()).isEqualTo(404);
    assertThat(get.code()).isEqualTo("TRANSACTION_NOT_FOUND");
    assertThat(reverse.status()).isEqualTo(404);
    assertThat(reverse.code()).isEqualTo("TRANSACTION_NOT_FOUND");
  }

  @Test
  void reversingATransferRestoresBothBalancesAndLinksTheTransactions() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    UUID transfer = api().transfer(alice, from, to, 300, "BRL").id();

    Api.Response reversal = reverse(transfer, "sent to the wrong person");

    assertThat(reversal.status()).isEqualTo(201);
    assertThat(reversal.headers().getLocation()).hasPath("/v1/transactions/" + reversal.id());
    assertThat(reversal.text("type")).isEqualTo("REVERSAL");
    assertThat(reversal.text("reversesTransactionId")).isEqualTo(transfer.toString());
    assertThat(reversal.text("description")).isEqualTo("sent to the wrong person");
    assertThat(postings(reversal))
        .containsExactly(Map.entry(from.toString(), 300L), Map.entry(to.toString(), -300L));
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
    assertThat(api().balance(bob, to)).isZero();
    assertThat(api().get("/v1/transactions/" + transfer, alice).text("reversedByTransactionId"))
        .isEqualTo(reversal.id().toString());
  }

  @Test
  void aTransactionIsReversedAtMostOnce() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().fundedAccount(bob, "BRL", 1_000);
    UUID transfer = api().transfer(alice, from, to, 300, "BRL").id();
    reverse(transfer, "first");

    Api.Response second = reverse(transfer, "second");

    assertThat(second.status()).isEqualTo(409);
    assertThat(second.code()).isEqualTo("TRANSACTION_ALREADY_REVERSED");
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
  }

  @Test
  void aReversalCannotItselfBeReversed() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    UUID reversal = reverse(api().transfer(alice, from, to, 300, "BRL").id(), "undo").id();

    Api.Response response = reverse(reversal, "undo the undo");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.code()).isEqualTo("REVERSAL_NOT_ALLOWED");
  }

  @Test
  void reversalFailsIfThePayeeAlreadySpentTheMoney() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    UUID transfer = api().transfer(alice, from, to, 300, "BRL").id();
    api().withdraw(bob, to, 250, "BRL");

    Api.Response response = reverse(transfer, "too late");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.code()).isEqualTo("INSUFFICIENT_FUNDS");
    assertThat(api().balance(alice, from)).isEqualTo(700);
    assertThat(api().balance(bob, to)).isEqualTo(50);
  }

  @Test
  void reversingADepositReturnsTheMoneyToSettlement() {
    UUID account = api().openAccount(alice, "BRL").id();
    UUID deposit = api().deposit(account, 800, "BRL").id();

    Api.Response reversal = reverse(deposit, "chargeback");

    assertThat(reversal.status()).isEqualTo(201);
    assertThat(api().balance(alice, account)).isZero();
  }

  @Test
  void retryingAReversalReplaysIt() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    UUID transfer = api().transfer(alice, from, to, 300, "BRL").id();
    String path = "/v1/transactions/" + transfer + "/reversal";

    Api.Response first = api().post(path, operator, "undo-1", Map.of("reason", "dup"));
    Api.Response retry = api().post(path, operator, "undo-1", Map.of("reason", "dup"));

    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.replayed()).isTrue();
    assertThat(retry.id()).isEqualTo(first.id());
    assertThat(retry.body()).as("a replay returns the original response").isEqualTo(first.body());
  }

  @Test
  void onlyOperatorsCanReverse() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(bob, "BRL").id();
    UUID transfer = api().transfer(alice, from, to, 300, "BRL").id();

    Api.Response response =
        api().post("/v1/transactions/" + transfer + "/reversal", alice, Map.of("reason", "mine"));

    assertThat(response.status()).isEqualTo(403);
  }

  @Test
  void aReasonIsRequired() {
    UUID account = api().fundedAccount(alice, "BRL", 100);
    UUID deposit =
        api()
            .get("/v1/accounts/" + account + "/entries", alice)
            .body()
            .get("items")
            .get(0)
            .get("transactionId")
            .asString()
            .transform(UUID::fromString);

    Api.Response response =
        api().post("/v1/transactions/" + deposit + "/reversal", operator, Map.of("reason", " "));

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  private Api.Response reverse(UUID transaction, String reason) {
    return api()
        .post("/v1/transactions/" + transaction + "/reversal", operator, Map.of("reason", reason));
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
