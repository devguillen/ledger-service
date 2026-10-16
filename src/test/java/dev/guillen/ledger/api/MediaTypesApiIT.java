package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The API reads and writes JSON only, as its contract says, and decides so before a handler runs: a
 * money operation answered with a 4xx must not have happened.
 */
class MediaTypesApiIT extends IntegrationTest {

  private final String alice = TestJwts.wallet();

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  /** Another body format would skip the strict JSON rules (duplicate fields, coercion...). */
  @Test
  void aYamlBodyIsUnsupportedAndMovesNoMoney() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    String yaml =
        "sourceAccountId: %s\ndestinationAccountId: %s\namount: 10.9\ncurrency: BRL\n"
            .formatted(from, to);

    Api.Response response =
        api().send("POST", "/v1/transfers", alice, "application/yaml", "*/*", yaml);

    assertThat(response.status()).isEqualTo(415);
    assertThat(response.code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
  }

  /** The 406 used to be decided while writing the response, after the transfer committed. */
  @Test
  void aPostWhoseAcceptRulesOutJsonIsRefusedBeforeMovingMoney() {
    UUID from = api().fundedAccount(alice, "BRL", 1_000);
    UUID to = api().openAccount(TestJwts.wallet(), "BRL").id();
    String json =
        "{\"sourceAccountId\":\"%s\",\"destinationAccountId\":\"%s\",\"amount\":100,\"currency\":\"BRL\"}"
            .formatted(from, to);

    Api.Response response =
        api().send("POST", "/v1/transfers", alice, "application/json", "text/html", json);

    assertThat(response.status()).isEqualTo(406);
    assertThat(response.headers().getLocation()).isNull();
    assertThat(api().balance(alice, from)).isEqualTo(1_000);
  }

  /** A success body labelled as an error, or written in another format, is not on offer. */
  @Test
  void aReadAcceptingOnlyProblemsOrYamlIsNotAcceptable() {
    UUID account = api().openAccount(alice, "BRL").id();

    assertThat(
            api()
                .send(
                    "GET", "/v1/accounts/" + account, alice, null, "application/problem+json", null)
                .status())
        .isEqualTo(406);
    assertThat(
            api()
                .send("GET", "/v1/accounts/" + account, alice, null, "application/yaml", null)
                .status())
        .isEqualTo(406);
  }

  /** An endpoint added later cannot forget: every API operation declares its media types. */
  @Test
  void everyOperationProducesJsonAndEveryBodyIsReadAsJson() {
    mappings
        .getHandlerMethods()
        .forEach(
            (info, method) -> {
              if (info.getPatternValues().stream().noneMatch(path -> path.startsWith("/v1"))) {
                return;
              }
              assertThat(info.getProducesCondition().getProducibleMediaTypes())
                  .as("%s produces", info)
                  .containsExactly(MediaType.APPLICATION_JSON);
              boolean readsABody =
                  java.util.Arrays.stream(method.getMethodParameters())
                      .anyMatch(parameter -> parameter.hasParameterAnnotation(RequestBody.class));
              if (readsABody) {
                assertThat(info.getConsumesCondition().getConsumableMediaTypes())
                    .as("%s consumes", info)
                    .containsExactly(MediaType.APPLICATION_JSON);
              }
            });
  }
}
