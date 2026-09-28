package dev.guillen.ledger.support;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A thin HTTP client for the running service. Never throws on error statuses. */
public final class Api {

  private final RestClient client;
  private final JsonMapper json;

  public Api(int port, JsonMapper json) {
    this.json = json;
    this.client =
        RestClient.builder()
            .baseUrl("http://localhost:" + port)
            .defaultStatusHandler(status -> true, (request, response) -> {})
            .build();
  }

  public record Response(int status, JsonNode body, HttpHeaders headers) {

    public String text(String field) {
      JsonNode node = body.get(field);
      return node == null || node.isNull() ? null : node.asString();
    }

    public long number(String field) {
      return body.get(field).asLong();
    }

    public String code() {
      return text("code");
    }

    public UUID id() {
      return UUID.fromString(text("id"));
    }

    public boolean replayed() {
      return "true".equals(headers.getFirst("Idempotent-Replayed"));
    }
  }

  public Response get(String path, String token) {
    return exchange(HttpMethod.GET, path, token, null, null);
  }

  public Response post(String path, String token, String idempotencyKey, Object body) {
    return exchange(HttpMethod.POST, path, token, idempotencyKey, body);
  }

  /** POST with a fresh idempotency key. */
  public Response post(String path, String token, Object body) {
    return post(path, token, UUID.randomUUID().toString(), body);
  }

  public Response openAccount(String token, String currency) {
    return post("/v1/accounts", token, Map.of("currency", currency));
  }

  private Response exchange(
      HttpMethod method, String path, String token, String idempotencyKey, Object body) {
    RestClient.RequestBodySpec request = client.method(method).uri(path);
    if (token != null) {
      request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
    if (idempotencyKey != null) {
      request.header("Idempotency-Key", idempotencyKey);
    }
    if (body != null) {
      request
          .contentType(MediaType.APPLICATION_JSON)
          .body(body instanceof String raw ? raw : json.writeValueAsString(body));
    }
    ResponseEntity<String> entity = request.retrieve().toEntity(String.class);
    String raw = entity.getBody();
    JsonNode parsed = raw == null || raw.isBlank() ? json.createObjectNode() : json.readTree(raw);
    return new Response(entity.getStatusCode().value(), parsed, entity.getHeaders());
  }
}
