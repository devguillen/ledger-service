package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;

class SecurityApiIT extends IntegrationTest {

  @Autowired OAuth2ResourceServerProperties resourceServer;

  @Test
  void requestsWithoutATokenAreUnauthenticated() {
    assertUnauthenticated(api().get("/v1/accounts", null));
  }

  /** RFC 9068 makes exp mandatory: a token without one would be valid forever. */
  @Test
  void tokensWithoutAnExpiryAreRejected() {
    assertUnauthenticated(
        api()
            .get(
                "/v1/accounts",
                TestJwts.tokenWithoutExpiry("user-" + UUID.randomUUID(), "wallet")));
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
  void tokensMintedForAnotherServiceAreRejected() {
    assertUnauthenticated(
        api().get("/v1/accounts", TestJwts.tokenForAudience("alice", "wallet", "billing-service")));
  }

  @Test
  void tokensWithoutAUsableSubjectAreRejected() {
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.token(null, "wallet")));
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.token(" ", "wallet")));
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.token("x".repeat(256), "wallet")));
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.token("system", "wallet")));
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.token("unknown", "wallet")));
    assertUnauthenticated(api().get("/v1/accounts", TestJwts.token("bad\u0000sub", "wallet")));
  }

  /** The production decoder reads the same property; without it the service must not start. */
  @Test
  void onlyTokensForThisServiceAreAcceptedUnlessConfiguredOtherwise() {
    assertThat(resourceServer.getJwt().getAudiences()).containsExactly("ledger-service");
  }

  /** Identity providers that follow RFC 9068 type their access tokens at+jwt. */
  @Test
  void accessTokensTypedAsRfc9068AreAccepted() {
    String token = TestJwts.tokenWithType("user-" + UUID.randomUUID(), "wallet", "at+jwt");

    assertThat(api().get("/v1/accounts", token).status()).isEqualTo(200);
  }

  /** A DPoP proof is a signed JWT too, but it is not an access token. */
  @Test
  void jwtsOfOtherTypesAreRejected() {
    String proof = TestJwts.tokenWithType("user-" + UUID.randomUUID(), "wallet", "dpop+jwt");

    assertUnauthenticated(api().get("/v1/accounts", proof));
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
