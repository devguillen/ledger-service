package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Every request body the API accepts is small, so the service refuses large ones before reading
 * them: otherwise any customer could make it buffer and parse megabytes per request.
 */
class RequestBodyLimitApiIT extends IntegrationTest {

  private static final int LIMIT = 64 * 1024;

  private final String alice = TestJwts.wallet();

  @Test
  void aBodyOverTheLimitIsRefusedWithoutMovingMoney() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();

    Api.Response response = api().post("/v1/transfers", alice, transferOfSize(from, to, LIMIT + 1));

    assertThat(response.status()).isEqualTo(413);
    assertThat(response.code()).isEqualTo("CONTENT_TOO_LARGE");
    assertThat(response.text("traceId")).isNotBlank();
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
  }

  @Test
  void aBodyExactlyAtTheLimitIsAccepted() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();

    Api.Response response = api().post("/v1/transfers", alice, transferOfSize(from, to, LIMIT));

    assertThat(response.status()).isEqualTo(201);
  }

  /** Without a Content-Length the size is only known while reading; the limit still holds. */
  @Test
  void aChunkedBodyOverTheLimitIsRefused() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    byte[] body = transferOfSize(from, to, LIMIT + 1).getBytes(StandardCharsets.UTF_8);

    Api.Response response = api().postChunked("/v1/transfers", alice, body);

    assertThat(response.status()).isEqualTo(413);
    assertThat(response.code()).isEqualTo("CONTENT_TOO_LARGE");
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
  }

  @Test
  void aSmallChunkedBodyIsAccepted() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    byte[] body = transferOfSize(from, to, 300).getBytes(StandardCharsets.UTF_8);

    assertThat(api().postChunked("/v1/transfers", alice, body).status()).isEqualTo(201);
  }

  /**
   * Nothing reads a form body before Spring Security, so an anonymous oversized form gets the 401
   * it deserves, never a 500 (which anyone could otherwise use to page on-call).
   */
  @Test
  void anOversizedFormBodyFromAnAnonymousCallerIsUnauthenticated() {
    byte[] body = ("amount=" + "1".repeat(LIMIT)).getBytes(StandardCharsets.UTF_8);

    Api.Response response =
        api().sendChunked("PUT", "/v1/transfers", null, "application/x-www-form-urlencoded", body);

    assertThat(response.status()).isEqualTo(401);
    assertThat(response.code()).isEqualTo("UNAUTHENTICATED");
  }

  /** An operation that reads a JSON body refuses a form before reading a byte of it. */
  @Test
  void anOversizedChunkedFormFromACustomerIsRefusedUnread() {
    byte[] body = ("amount=" + "1".repeat(3 * LIMIT)).getBytes(StandardCharsets.UTF_8);

    Api.Response response =
        api()
            .sendChunked("POST", "/v1/transfers", alice, "application/x-www-form-urlencoded", body);

    assertThat(response.status()).isEqualTo(415);
    assertThat(response.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
  }

  /**
   * An operation without a body still reads a form's parameters when asked for its query
   * parameters, and Tomcat stops reading at the limit: a 413, never a 500.
   */
  @Test
  void anOversizedChunkedFormToAnOperationWithoutABodyIsTooLargeNotAServerError() {
    byte[] body = ("amount=" + "1".repeat(3 * LIMIT)).getBytes(StandardCharsets.UTF_8);

    Api.Response response =
        api()
            .sendChunked(
                "POST",
                "/v1/holds/" + UUID.randomUUID() + "/void",
                TestJwts.operator(),
                "application/x-www-form-urlencoded",
                body);

    assertThat(response.status()).isEqualTo(413);
    assertThat(response.code()).isEqualTo("CONTENT_TOO_LARGE");
    assertThat(response.text("traceId")).isNotBlank();
  }

  /** The API reads JSON only; a multipart body is refused without being parsed or spooled. */
  @Test
  void aMultipartBodyIsNotParsed() {
    byte[] body =
        ("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f\"\r\n\r\n"
                + "x".repeat(1_000)
                + "\r\n--b--\r\n")
            .getBytes(StandardCharsets.UTF_8);

    Api.Response response =
        api().sendChunked("POST", "/v1/transfers", alice, "multipart/form-data; boundary=b", body);

    assertThat(response.status()).isEqualTo(415);
    assertThat(response.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
  }

  /** 500 characters (the description maximum), each an emoji escaped as a surrogate pair. */
  @Test
  void theLargestLegitimateRequestStillFits() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    String description = "\\uD83D\\uDCB8".repeat(500);
    String body =
        """
        {"sourceAccountId":"%s","destinationAccountId":"%s","amount":1,"currency":"BRL",\
        "description":"%s"}"""
            .formatted(from, to, description);

    Api.Response response = api().post("/v1/transfers", alice, body);

    assertThat(response.status()).isEqualTo(201);
    assertThat(response.text("description")).isEqualTo("\uD83D\uDCB8".repeat(500));
  }

  /** A valid transfer of 1 cent, padded with JSON whitespace to exactly {@code bytes} bytes. */
  private static String transferOfSize(UUID from, UUID to, int bytes) {
    String json =
        """
        {"sourceAccountId":"%s","destinationAccountId":"%s","amount":1,"currency":"BRL"}"""
            .formatted(from, to);
    String padded = json.substring(0, json.length() - 1) + " ".repeat(bytes - json.length()) + "}";
    assertThat(padded.getBytes(StandardCharsets.UTF_8)).hasSize(bytes);
    return padded;
  }
}
