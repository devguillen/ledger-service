package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class AccountsApiIT extends IntegrationTest {

  @Autowired JdbcClient jdbc;

  private final String alice = TestJwts.wallet();

  @Test
  void opensAnEmptyAccountOwnedByTheCaller() {
    Api.Response response = api().openAccount(alice, "BRL");

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.headers().getLocation()).hasPath("/v1/accounts/" + response.id());
    assertThat(response.text("ownerId")).isEqualTo(TestJwts.subjectOf(alice));
    assertThat(response.text("type")).isEqualTo("CUSTOMER");
    assertThat(response.text("currency")).isEqualTo("BRL");
    assertThat(response.number("balance")).isZero();
    assertThat(response.number("availableBalance")).isZero();
    assertThat(response.number("heldAmount")).isZero();
    assertThat(response.text("createdAt")).isNotBlank();
    assertThat(response.replayed()).isFalse();
  }

  @Test
  void openingAnAccountRecordsAnAccountOpenedEvent() {
    UUID account = api().openAccount(alice, "EUR").id();

    var events =
        jdbc.sql(
                "SELECT event_type, aggregate_type, payload->>'ownerId' AS owner, "
                    + "payload->>'currency' AS currency FROM outbox_events WHERE aggregate_id = ?")
            .param(account)
            .query(
                (rs, row) ->
                    List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
            .list();

    assertThat(events)
        .containsExactly(List.of("AccountOpened", "ACCOUNT", TestJwts.subjectOf(alice), "EUR"));
  }

  @Test
  void retryingWithTheSameKeyReturnsTheSameAccount() {
    var body = Map.of("currency", "USD");
    Api.Response first = api().post("/v1/accounts", alice, "open-usd", body);

    Api.Response retry = api().post("/v1/accounts", alice, "open-usd", body);

    assertThat(retry.status()).isEqualTo(201);
    assertThat(retry.id()).isEqualTo(first.id());
    assertThat(retry.body()).as("a replay returns the original response").isEqualTo(first.body());
    assertThat(retry.replayed()).isTrue();
    assertThat(api().get("/v1/accounts", alice).body().get("items")).hasSize(1);
  }

  @Test
  void reusingAKeyForADifferentRequestIsRejected() {
    api().post("/v1/accounts", alice, "reused", Map.of("currency", "USD"));

    Api.Response response = api().post("/v1/accounts", alice, "reused", Map.of("currency", "EUR"));

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    assertThat(response.headers().getContentType()).hasToString("application/problem+json");
  }

  @Test
  void anIdempotencyKeyIsRequired() {
    Api.Response response = api().post("/v1/accounts", alice, null, Map.of("currency", "BRL"));

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("IDEMPOTENCY_KEY_MISSING");
  }

  @Test
  void malformedIdempotencyKeysAreRejected() {
    Api.Response withSpace =
        api().post("/v1/accounts", alice, "has space", Map.of("currency", "BRL"));
    Api.Response tooLong =
        api().post("/v1/accounts", alice, "k".repeat(256), Map.of("currency", "BRL"));

    assertThat(withSpace.status()).isEqualTo(400);
    assertThat(withSpace.code()).isEqualTo("VALIDATION_FAILED");
    assertThat(tooLong.status()).isEqualTo(400);
    assertThat(tooLong.code()).isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void aRequestWithTwoIdempotencyKeysIsRejected() {
    Api.Response response =
        api().postWithKeys("/v1/accounts", alice, Map.of("currency", "BRL"), "first", "second");

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void unsupportedCurrencyIsRejected() {
    Api.Response response = api().openAccount(alice, "brl");

    assertThat(response.status()).isEqualTo(422);
    assertThat(response.code()).isEqualTo("UNSUPPORTED_CURRENCY");
  }

  @Test
  void customersCannotSeeOtherCustomersAccounts() {
    UUID account = api().openAccount(alice, "BRL").id();

    Api.Response asBob = api().get("/v1/accounts/" + account, TestJwts.wallet());
    Api.Response asOperator = api().get("/v1/accounts/" + account, TestJwts.operator());
    Api.Response asAlice = api().get("/v1/accounts/" + account, alice);

    assertThat(asBob.status()).isEqualTo(404);
    assertThat(asBob.code()).isEqualTo("ACCOUNT_NOT_FOUND");
    assertThat(asOperator.status()).isEqualTo(200);
    assertThat(asAlice.status()).isEqualTo(200);
    assertThat(asAlice.id()).isEqualTo(account);
  }

  @Test
  void unknownAccountIsNotFound() {
    Api.Response response = api().get("/v1/accounts/" + UUID.randomUUID(), alice);

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.code()).isEqualTo("ACCOUNT_NOT_FOUND");
  }

  @Test
  void listingReturnsOnlyTheCallersAccounts() {
    UUID brl = api().openAccount(alice, "BRL").id();
    UUID eur = api().openAccount(alice, "EUR").id();
    api().openAccount(TestJwts.wallet(), "BRL");

    Api.Response response = api().get("/v1/accounts", alice);

    assertThat(response.status()).isEqualTo(200);
    assertThat(ids(response)).containsExactly(brl, eur);
    assertThat(response.text("nextCursor")).isNull();
  }

  @Test
  void listingPagesThroughTheCallersAccountsOldestFirst() {
    UUID first = api().openAccount(alice, "BRL").id();
    UUID second = api().openAccount(alice, "USD").id();
    UUID third = api().openAccount(alice, "EUR").id();

    Api.Response page1 = api().get("/v1/accounts?limit=2", alice);
    Api.Response page2 =
        api().get("/v1/accounts?limit=2&cursor=" + page1.text("nextCursor"), alice);

    assertThat(ids(page1)).containsExactly(first, second);
    assertThat(page1.text("nextCursor")).isNotBlank();
    assertThat(ids(page2)).containsExactly(third);
    assertThat(page2.text("nextCursor")).isNull();
  }

  @Test
  void listingRejectsCursorsItDidNotIssue() {
    UUID account = api().fundedAccount(alice, "BRL", 100);
    api().withdraw(alice, account, 10, "BRL");
    String statementCursor =
        api().get("/v1/accounts/" + account + "/entries?limit=1", alice).text("nextCursor");

    for (String cursor : List.of("definitely-not-a-cursor", statementCursor)) {
      Api.Response response = api().get("/v1/accounts?cursor=" + cursor, alice);

      assertThat(response.status()).as(cursor).isEqualTo(400);
      assertThat(response.code()).as(cursor).isEqualTo("VALIDATION_FAILED");
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 101, -1})
  void listingPageSizeMustBeBetweenOneAndOneHundred(int limit) {
    Api.Response response = api().get("/v1/accounts?limit=" + limit, alice);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  private static List<UUID> ids(Api.Response page) {
    return page.body()
        .get("items")
        .valueStream()
        .map(node -> UUID.fromString(node.get("id").asString()))
        .toList();
  }
}
