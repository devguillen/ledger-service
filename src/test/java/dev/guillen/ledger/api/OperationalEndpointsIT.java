package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import dev.guillen.ledger.support.TestJwts;
import java.net.http.HttpClient;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

class OperationalEndpointsIT extends IntegrationTest {

  @LocalManagementPort int managementPort;
  @LocalServerPort int apiPort;
  @Autowired DataSource dataSource;

  @Test
  void probesAreServedOnTheManagementPortWithoutAToken() {
    assertThat(management("/actuator/health/readiness").getStatusCode().value()).isEqualTo(200);
    assertThat(management("/actuator/health/liveness").getBody()).contains("\"UP\"");
  }

  @Test
  void prometheusScrapeExposesLedgerMetrics() {
    String alice = TestJwts.wallet();
    UUID from = api().fundedAccount(alice, "BRL", 100);
    api().transfer(alice, from, api().openAccount(TestJwts.wallet(), "BRL").id(), 1, "BRL");

    String scrape = management("/actuator/prometheus").getBody();

    assertThat(scrape)
        .contains("ledger_transactions_posted_total{")
        .contains("ledger_outbox_pending")
        .contains("ledger_reconciliation_mismatches")
        // Buckets feed the p95/p99 panels and the LedgerSlowRequests alert.
        .contains("http_server_requests_seconds_bucket{");
  }

  /** The "stalled" alerts in ops/prometheus/alerts.yml query these exact names. */
  @Test
  void prometheusScrapeExposesWhenTheJobsLastRan() {
    String scrape = management("/actuator/prometheus").getBody();

    assertThat(scrape)
        .contains("ledger_outbox_observed_timestamp_seconds")
        .contains("ledger_reconciliation_completed_timestamp_seconds");
  }

  @Test
  void metricsStayScrapeableWhileTheConnectionPoolIsExhausted() throws Exception {
    int poolSize = dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize();
    management("/actuator/prometheus"); // warm up: the first request initializes the endpoint
    List<Connection> held = new ArrayList<>();
    try {
      for (int i = 0; i < poolSize; i++) {
        held.add(dataSource.getConnection());
      }
      var factory = new JdkClientHttpRequestFactory(HttpClient.newHttpClient());
      factory.setReadTimeout(Duration.ofSeconds(2));

      ResponseEntity<String> scrape =
          RestClient.builder()
              .requestFactory(factory)
              .build()
              .get()
              .uri("http://localhost:" + managementPort + "/actuator/prometheus")
              .retrieve()
              .toEntity(String.class);

      assertThat(scrape.getStatusCode().value()).isEqualTo(200);
      assertThat(scrape.getBody()).contains("ledger_outbox_pending");
    } finally {
      for (Connection connection : held) {
        connection.close();
      }
    }
  }

  @Test
  void actuatorIsNotReachableOnThePublicApiPort() {
    ResponseEntity<String> response = get("http://localhost:" + apiPort + "/actuator/health");

    assertThat(response.getStatusCode().value()).isNotEqualTo(200);
  }

  @Test
  void problemResponsesCarryATraceIdForSupport() {
    Api.Response response = api().get("/v1/accounts/" + UUID.randomUUID(), TestJwts.wallet());

    assertThat(response.status()).isEqualTo(404);
    assertThat(response.text("traceId")).matches("[0-9a-f]{32}");
  }

  @Test
  void openApiDocumentsBearerAuthAndIdempotencyKeys() {
    JsonNode docs = api().get("/v3/api-docs", null).body();

    JsonNode scheme = docs.at("/components/securitySchemes/bearer-jwt");
    assertThat(scheme.get("type").asString()).isEqualTo("http");
    assertThat(scheme.get("scheme").asString()).isEqualTo("bearer");
    assertThat(docs.at("/info/title").asString()).isEqualTo("Ledger Service API");
    JsonNode transferParams = docs.at("/paths/~1v1~1transfers/post/parameters");
    assertThat(transferParams.valueStream())
        .anySatisfy(
            p -> {
              assertThat(p.get("name").asString()).isEqualTo("Idempotency-Key");
              assertThat(p.get("in").asString()).isEqualTo("header");
              assertThat(p.get("required").asBoolean()).isTrue();
            });
  }

  private ResponseEntity<String> management(String path) {
    return get("http://localhost:" + managementPort + path);
  }

  private static ResponseEntity<String> get(String url) {
    return RestClient.create()
        .get()
        .uri(url)
        .retrieve()
        .onStatus(status -> true, (request, response) -> {})
        .toEntity(String.class);
  }
}
