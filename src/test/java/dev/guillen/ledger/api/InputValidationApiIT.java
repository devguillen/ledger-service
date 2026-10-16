package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Malformed input must produce a 400 problem, never a 500 and never a partial effect. */
class InputValidationApiIT extends IntegrationTest {

  private static final String ALICE = TestJwts.wallet();
  private static UUID from;
  private static UUID to;

  static Stream<Arguments> malformedTransfers() {
    return Stream.of(
        Arguments.of("fractional amount", body("10.5", "\"BRL\"", "")),
        Arguments.of("amount as a string", body("\"100\"", "\"BRL\"", "")),
        Arguments.of("zero amount", body("0", "\"BRL\"", "")),
        Arguments.of("negative amount", body("-1", "\"BRL\"", "")),
        Arguments.of("amount above the cap", body("1000000000001", "\"BRL\"", "")),
        Arguments.of("amount beyond a long", body("99999999999999999999", "\"BRL\"", "")),
        Arguments.of(
            "missing amount",
            "{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"currency\":\"BRL\"}"),
        Arguments.of("missing currency", body("10", "null", "")),
        Arguments.of("currency as a number", body("10", "978", "")),
        Arguments.of("description as a number", body("10", "\"BRL\"", ",\"description\":42")),
        Arguments.of("description as a boolean", body("10", "\"BRL\"", ",\"description\":true")),
        Arguments.of("unknown field", body("10", "\"BRL\"", ",\"sneaky\":true")),
        // Parsers disagree on which duplicate wins, so a proxy and the service could read two
        // different amounts from the same request.
        Arguments.of("duplicate field", body("10", "\"BRL\"", ",\"amount\":900")),
        Arguments.of("a second JSON value after the body", body("10", "\"BRL\"", "") + "{}"),
        Arguments.of("trailing garbage after the body", body("10", "\"BRL\"", "") + "]"),
        Arguments.of(
            "description too long",
            body("10", "\"BRL\"", ",\"description\":\"" + "x".repeat(501) + "\"")),
        // 501 characters, each an emoji written as a JSON-escaped surrogate pair.
        Arguments.of(
            "description too long in characters outside the BMP",
            body("10", "\"BRL\"", ",\"description\":\"" + "\\uD83D\\uDCB8".repeat(501) + "\"")),
        // JSON-escaped (\\u0000 in the JSON text): valid JSON that decodes to a control character.
        Arguments.of(
            "description with a NUL character",
            body("10", "\"BRL\"", ",\"description\":\"rent\\u0000\"")),
        Arguments.of(
            "description with a control character",
            body("10", "\"BRL\"", ",\"description\":\"rent\\u0007\"")),
        // An unpaired UTF-16 surrogate is valid JSON but cannot be stored as UTF-8 faithfully.
        Arguments.of(
            "description with an unpaired surrogate",
            body("10", "\"BRL\"", ",\"description\":\"rent\\ud800\"")),
        Arguments.of("broken JSON", "{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\","),
        Arguments.of("empty body", ""),
        Arguments.of(
            "account id is not a UUID",
            "{\"sourceAccountId\":\"nope\",\"destinationAccountId\":\"%s\",\"amount\":10,\"currency\":\"BRL\"}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("malformedTransfers")
  void malformedTransfersAreRejectedAsBadRequests(String label, String template) {
    setUpAccounts();
    String json = template.isEmpty() ? " " : template.formatted(from, to);

    Api.Response response = api().post("/v1/transfers", ALICE, json);

    assertThat(response.status()).as(label).isEqualTo(400);
    assertThat(response.code()).as(label).isEqualTo("VALIDATION_FAILED");
    assertThat(api().balance(ALICE, from)).as(label).isEqualTo(1_000);
  }

  @Test
  void freeTextIsRejectedAtTheEdgeWithAFieldError() {
    setUpAccounts();
    String json = body("10", "\"BRL\"", ",\"description\":\"rent\\u0000\"").formatted(from, to);

    Api.Response response = api().post("/v1/transfers", ALICE, json);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.body().get("errors").valueStream().map(e -> e.get("field").asString()))
        .containsExactly("description");
  }

  @Test
  void aNonUuidPathSegmentIsABadRequest() {
    Api.Response response = api().get("/v1/accounts/not-a-uuid", ALICE);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void anUnknownRouteOutsideTheApiIsNotFoundForAuthorizedCallersAndHiddenFromAnonymousOnes() {
    Api.Response authorized = api().get("/nothing-here", ALICE);
    Api.Response anonymous = api().get("/nothing-here", null);

    assertThat(authorized.status()).isEqualTo(404);
    assertThat(authorized.code()).isEqualTo("NOT_FOUND");
    assertThat(anonymous.status()).isEqualTo(401);
  }

  /**
   * Spring Security's firewall rejects some URLs before Spring MVC sees them; the client still gets
   * a problem with a code and a trace id.
   */
  @ParameterizedTest
  @ValueSource(strings = {"/v1//accounts", "/v1/accounts;x=y"})
  void aUrlRejectedBeforeSpringMvcIsStillAProblem(String path) {
    Api.Response response = api().getExact(path, ALICE);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.headers().getContentType()).hasToString("application/problem+json");
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
    assertThat(response.text("traceId")).isNotBlank();
  }

  /** Tomcat refuses these query strings while parsing them; the client still gets a 400 problem. */
  @ParameterizedTest
  @ValueSource(strings = {"cursor=%zz", "cursor=%", "MANY"})
  void aQueryStringTomcatCannotParseIsABadRequest(String query) {
    String q = query.equals("MANY") ? "a=1&".repeat(1_001) + "limit=5" : query;

    Api.Response response = api().getRaw("/v1/accounts?" + q, ALICE);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
    assertThat(response.text("traceId")).isNotBlank();
  }

  /** Which of two values the client meant is a guess, as for a repeated field or header. */
  @Test
  void aRepeatedQueryParameterIsABadRequest() {
    Api.Response response = api().get("/v1/accounts?limit=1&limit=500", ALICE);

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  /**
   * Tomcat refuses malformed HTTP before the application sees it; the client still gets the API's
   * problem, not an HTML page.
   */
  @ParameterizedTest
  @ValueSource(strings = {"/v1/accounts/%zz", "BAD_HEADER", "BAD_LENGTH"})
  void malformedHttpIsStillAProblem(String request) {
    Api.Response response =
        switch (request) {
          case "BAD_HEADER" -> api().getRaw("/v1/accounts", ALICE, "Bad Header: x");
          case "BAD_LENGTH" -> api().getRaw("/v1/accounts", ALICE, "Content-Length: abc");
          default -> api().getRaw(request, ALICE);
        };

    assertThat(response.status()).isEqualTo(400);
    assertThat(response.headers().getContentType()).hasToString("application/problem+json");
    assertThat(response.code()).isEqualTo("VALIDATION_FAILED");
  }

  /**
   * The error page renders failures; asked for directly, it is just a route that does not exist.
   */
  @Test
  void theErrorPageIsNotAnEndpoint() {
    Api.Response anonymous = api().get("/error", null);
    Api.Response authorized = api().get("/error", ALICE);
    Api.Response posted = api().post("/error", ALICE, "{}");

    assertThat(anonymous.status()).isEqualTo(401);
    assertThat(authorized.status()).isEqualTo(404);
    assertThat(authorized.code()).isEqualTo("NOT_FOUND");
    assertThat(posted.status()).isEqualTo(404);
  }

  @Test
  void aResponseTypeTheApiCannotProduceIsNotAcceptable() {
    setUpAccounts();

    Api.Response response = api().getAccepting("/v1/accounts/" + from, ALICE, "application/xml");

    assertThat(response.status()).isEqualTo(406);
  }

  @Test
  void anUnknownRouteIsNotFound() {
    Api.Response response = api().get("/v1/nothing-here", ALICE);

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.code()).isEqualTo("NOT_FOUND");
  }

  private void setUpAccounts() {
    if (from == null) {
      from = api().fundedAccount(ALICE, "BRL", 1_000);
      to = api().openAccount(TestJwts.wallet(), "BRL").id();
    }
  }

  private static String body(String amount, String currency, String extra) {
    return "{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":"
        + amount
        + ",\"currency\":"
        + currency
        + extra
        + "}";
  }
}
