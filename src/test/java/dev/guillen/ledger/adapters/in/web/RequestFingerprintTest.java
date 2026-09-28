package dev.guillen.ledger.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RequestFingerprintTest {

  private final JsonMapper json = JsonMapper.builder().build();

  record Body(String currency, long amount) {}

  @Test
  void isTheSha256OfMethodPathAndJsonBody() {
    // echo -n 'POST /v1/transfers\n{"currency":"BRL","amount":10}' | sha256sum
    assertThat(RequestFingerprint.of("POST", "/v1/transfers", new Body("BRL", 10), json))
        .isEqualTo("82efec1e6165368d2492e6d4178cf199ecb182fae66bccf829a59552352dc333");
  }

  @Test
  void aMissingBodyIsFingerprintedAsEmpty() {
    assertThat(RequestFingerprint.of("POST", "/v1/holds/1/void", null, json))
        .isEqualTo("51dc88d4fc7bb6cd72735da64eb9ec6cbb8422d3f37f031757876ce37f5e70c5");
  }

  @Test
  void differsWhenOnlyThePathDiffers() {
    var body = new Body("BRL", 10);

    assertThat(RequestFingerprint.of("POST", "/v1/transfers", body, json))
        .isNotEqualTo(RequestFingerprint.of("POST", "/v1/withdrawals", body, json));
  }

  @Test
  void differsWhenOnlyTheBodyDiffers() {
    assertThat(RequestFingerprint.of("POST", "/v1/accounts", Map.of("currency", "BRL"), json))
        .isNotEqualTo(
            RequestFingerprint.of("POST", "/v1/accounts", Map.of("currency", "USD"), json));
  }
}
