package dev.guillen.ledger.support;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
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
  private final int port;

  public Api(int port, JsonMapper json) {
    this.json = json;
    this.port = port;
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

  public Response deposit(UUID account, long amount, String currency) {
    return post(
        "/v1/deposits",
        TestJwts.operator(),
        Map.of("accountId", account, "amount", amount, "currency", currency));
  }

  public Response withdraw(String token, UUID account, long amount, String currency) {
    return post(
        "/v1/withdrawals",
        token,
        Map.of("accountId", account, "amount", amount, "currency", currency));
  }

  public Response transfer(String token, UUID from, UUID to, long amount, String currency) {
    return post(
        "/v1/transfers",
        token,
        Map.of(
            "sourceAccountId", from,
            "destinationAccountId", to,
            "amount", amount,
            "currency", currency));
  }

  /** Opens an account for the token's owner and funds it through an operator deposit. */
  public UUID fundedAccount(String token, String currency, long amount) {
    UUID account = openAccount(token, currency).id();
    if (amount > 0) {
      Response deposit = deposit(account, amount, currency);
      if (deposit.status() != 201) {
        throw new IllegalStateException("funding failed: " + deposit.body());
      }
    }
    return account;
  }

  public long balance(String token, UUID account) {
    return get("/v1/accounts/" + account, token).number("balance");
  }

  /**
   * POSTs {@code body} with chunked transfer encoding, so the server learns its size only by
   * reading it: there is no Content-Length header.
   */
  public Response postChunked(String path, String token, byte[] body) {
    return sendChunked("POST", path, token, MediaType.APPLICATION_JSON_VALUE, body);
  }

  /** GET with the path sent exactly as written; RestClient would normalize "//" away. */
  public Response getExact(String path, String token) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
    if (token != null) {
      builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
    return send(builder.build());
  }

  /**
   * GETs {@code target} written byte for byte, even where java.net.URI would refuse it (a malformed
   * percent escape, for example). HTTP/1.0, so the response is never chunked.
   */
  public Response getRaw(String target, String token, String... headerLines) {
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(10_000);
      StringBuilder extra = new StringBuilder();
      for (String line : headerLines) {
        extra.append(line).append("\r\n");
      }
      String request =
          "GET "
              + target
              + " HTTP/1.0\r\nHost: localhost\r\nAuthorization: Bearer "
              + token
              + "\r\n"
              + extra
              + "\r\n";
      socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
      String raw = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      int split = raw.indexOf("\r\n\r\n");
      String[] head = raw.substring(0, split).split("\r\n");
      HttpHeaders headers = new HttpHeaders();
      for (int i = 1; i < head.length; i++) {
        int colon = head[i].indexOf(':');
        headers.add(head[i].substring(0, colon).trim(), head[i].substring(colon + 1).trim());
      }
      String body = raw.substring(split + 4);
      JsonNode parsed = parse(body);
      return new Response(Integer.parseInt(head[0].split(" ")[1]), parsed, headers);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Sends {@code body} as is, with the given Content-Type and Accept (and a fresh key on POST). */
  public Response send(
      String method, String path, String token, String contentType, String accept, String body) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header(HttpHeaders.ACCEPT, accept)
            .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
    if (contentType != null) {
      builder.header(HttpHeaders.CONTENT_TYPE, contentType);
    }
    if (method.equals("POST")) {
      builder.header("Idempotency-Key", UUID.randomUUID().toString());
    }
    return send(builder.build());
  }

  /** GET with an explicit Accept header. */
  public Response getAccepting(String path, String token, String accept) {
    return send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .header(HttpHeaders.ACCEPT, accept)
            .GET()
            .build());
  }

  /** POSTs {@code body} with one Idempotency-Key header line per key. */
  public Response postWithKeys(String path, String token, Object body, String... keys) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .POST(BodyPublishers.ofString(json.writeValueAsString(body)));
    for (String key : keys) {
      builder.header("Idempotency-Key", key);
    }
    return send(builder.build());
  }

  /** Sends {@code body} chunked (no Content-Length) with any method and content type. */
  public Response sendChunked(
      String method, String path, String token, String contentType, byte[] body) {
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header(HttpHeaders.CONTENT_TYPE, contentType)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .method(method, BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)));
    if (token != null) {
      builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
    return send(builder.build());
  }

  private Response send(HttpRequest request) {
    try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      HttpResponse<String> response = http.send(request, BodyHandlers.ofString());
      HttpHeaders headers = new HttpHeaders();
      response.headers().map().forEach(headers::addAll);
      String raw = response.body();
      JsonNode parsed = parse(raw);
      return new Response(response.statusCode(), parsed, headers);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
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
    JsonNode parsed = parse(raw);
    return new Response(entity.getStatusCode().value(), parsed, entity.getHeaders());
  }

  /** The body as JSON; a body that is not JSON (an HTML error page) is kept under "raw". */
  private JsonNode parse(String raw) {
    if (raw == null || raw.isBlank()) {
      return json.createObjectNode();
    }
    try {
      return json.readTree(raw);
    } catch (tools.jackson.core.JacksonException notJson) {
      return json.createObjectNode().put("raw", raw);
    }
  }
}
