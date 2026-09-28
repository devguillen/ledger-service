package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;

class StatementApiIT extends IntegrationTest {

  private final String alice = TestJwts.wallet();
  private final String bob = TestJwts.wallet();

  @Test
  void pagesNewestFirstWithRunningBalances() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);
    UUID payee = api().openAccount(bob, "BRL").id();
    for (int i = 0; i < 4; i++) {
      api().transfer(alice, account, payee, 100, "BRL");
    }

    Api.Response page1 = statement(account, null, 2);
    Api.Response page2 = statement(account, page1.text("nextCursor"), 2);
    Api.Response page3 = statement(account, page2.text("nextCursor"), 2);

    assertThat(entries(page1))
        .containsExactly(tuple("TRANSFER", -100L, 600L), tuple("TRANSFER", -100L, 700L));
    assertThat(entries(page2))
        .containsExactly(tuple("TRANSFER", -100L, 800L), tuple("TRANSFER", -100L, 900L));
    assertThat(entries(page3)).containsExactly(tuple("DEPOSIT", 1_000L, 1_000L));
    assertThat(page3.text("nextCursor")).isNull();
  }

  @Test
  void newActivityDoesNotShiftOrDuplicateOlderPages() {
    UUID account = api().fundedAccount(alice, "BRL", 1_000);
    UUID payee = api().openAccount(bob, "BRL").id();
    for (int i = 0; i < 3; i++) {
      api().transfer(alice, account, payee, 100, "BRL");
    }
    Api.Response page1 = statement(account, null, 2);

    api().transfer(alice, account, payee, 50, "BRL");
    Api.Response page2 = statement(account, page1.text("nextCursor"), 2);

    assertThat(entries(page2))
        .containsExactly(tuple("TRANSFER", -100L, 900L), tuple("DEPOSIT", 1_000L, 1_000L));
    assertThat(transactionIds(page2)).doesNotContainAnyElementsOf(transactionIds(page1));
  }

  @Test
  void aTamperedCursorIsRejected() {
    UUID account = api().openAccount(alice, "BRL").id();

    Api.Response response = statement(account, "definitely-not-a-cursor", 2);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 101, -1})
  void pageSizeMustBeBetweenOneAndOneHundred(int limit) {
    UUID account = api().openAccount(alice, "BRL").id();

    Api.Response response = statement(account, null, limit);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void customersCannotReadSomeoneElsesStatement() {
    UUID account = api().fundedAccount(alice, "BRL", 100);

    Api.Response response = api().get("/v1/accounts/" + account + "/entries", bob);

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.code()).isEqualTo("ACCOUNT_NOT_FOUND");
  }

  private Api.Response statement(UUID account, String cursor, int limit) {
    String path = "/v1/accounts/" + account + "/entries?limit=" + limit;
    return api().get(cursor == null ? path : path + "&cursor=" + cursor, alice);
  }

  private static List<org.assertj.core.groups.Tuple> entries(Api.Response page) {
    return page.body()
        .get("items")
        .valueStream()
        .map(
            (JsonNode e) ->
                tuple(
                    e.get("type").asString(),
                    e.get("amount").asLong(),
                    e.get("balanceAfter").asLong()))
        .toList();
  }

  private static List<String> transactionIds(Api.Response page) {
    return page.body()
        .get("items")
        .valueStream()
        .map((JsonNode e) -> e.get("transactionId").asString())
        .toList();
  }
}
