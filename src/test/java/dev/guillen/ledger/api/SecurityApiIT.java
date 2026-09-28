package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SecurityApiIT extends IntegrationTest {

  @Test
  void requestsWithoutATokenAreUnauthenticated() {
    assertUnauthenticated(api().get("/v1/accounts", null));
  }

  @Test
  void expiredTokensAreRejected() {
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.expiredToken("alice", "wallet")));
  }

  @Test
  void tokensFromAnotherIssuerAreRejected() {
    assertUnauthenticated(
        api().get("/v1/accounts", TestJwts.tokenWithIssuer("alice", "wallet", "https://evil")));
  }

  @Test
  void tokensWithAForgedSignatureAreRejected() {
    assertUnauthenticated(
        api().get("/v1/accounts", TestJwts.tokenSignedByAnotherKey("alice", "wallet")));
  }

  @Test
  void customersCannotUseOperatorEndpoints() {
    Api.Response response =
        api()
            .post(
                "/v1/deposits",
                TestJwts.wallet(),
                Map.of("accountId", UUID.randomUUID(), "amount", 100, "currency", "BRL"));

    assertForbidden(response);
  }

  @Test
  void tokensWithoutALedgerScopeAreForbidden() {
    assertForbidden(api().get("/v1/accounts", TestJwts.token("alice", "profile")));
  }

  @Test
  void apiDocumentationIsPublic() {
    assertThat(api().get("/v3/api-docs", null).status()).isEqualTo(200);
  }

  private static void assertUnauthenticated(Api.Response response) {
    assertThat(response.status()).isEqualTo(401);
    assertThat(response.code()).isEqualTo("UNAUTHENTICATED");
    assertThat(response.headers().getContentType()).hasToString("application/problem+json");
    assertThat(response.headers().getFirst("WWW-Authenticate")).startsWith("Bearer");
  }

  private static void assertForbidden(Api.Response response) {
    assertThat(response.status()).isEqualTo(403);
    assertThat(response.code()).isEqualTo("ACCESS_DENIED");
    assertThat(response.headers().getContentType()).hasToString("application/problem+json");
  }
}
