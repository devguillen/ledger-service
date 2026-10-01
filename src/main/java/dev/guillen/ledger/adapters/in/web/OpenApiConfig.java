package dev.guillen.ledger.adapters.in.web;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The OpenAPI document, which {@code OpenApiContractIT} pins to {@code docs/openapi.json}. Handler
 * method names are the operation ids, so they are unique and stable. Create endpoints declare
 * {@code @ResponseStatus(CREATED)} so the contract shows 201; the response they build carries the
 * same status.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

  private static final String BEARER = "bearer-jwt";
  private static final String PROBLEM = "Problem";

  /** The problem statuses each operation can answer with, besides 401, 403 and 503. */
  private static final Map<String, List<HttpStatus>> ERRORS =
      Map.ofEntries(
          Map.entry("openAccount", List.of(BAD_REQUEST, UNPROCESSABLE_CONTENT)),
          Map.entry("listAccounts", List.of(BAD_REQUEST)),
          Map.entry("getAccount", List.of(BAD_REQUEST, NOT_FOUND)),
          Map.entry("getStatement", List.of(BAD_REQUEST, NOT_FOUND)),
          Map.entry("deposit", List.of(BAD_REQUEST, NOT_FOUND, UNPROCESSABLE_CONTENT)),
          Map.entry("withdraw", List.of(BAD_REQUEST, NOT_FOUND, UNPROCESSABLE_CONTENT)),
          Map.entry("transfer", List.of(BAD_REQUEST, NOT_FOUND, UNPROCESSABLE_CONTENT)),
          Map.entry("getTransaction", List.of(BAD_REQUEST, NOT_FOUND)),
          Map.entry(
              "reverseTransaction",
              List.of(BAD_REQUEST, NOT_FOUND, CONFLICT, UNPROCESSABLE_CONTENT)),
          Map.entry("authorizeHold", List.of(BAD_REQUEST, NOT_FOUND, UNPROCESSABLE_CONTENT)),
          Map.entry("getHold", List.of(BAD_REQUEST, NOT_FOUND)),
          Map.entry(
              "captureHold", List.of(BAD_REQUEST, NOT_FOUND, CONFLICT, UNPROCESSABLE_CONTENT)),
          Map.entry("voidHold", List.of(BAD_REQUEST, NOT_FOUND, CONFLICT, UNPROCESSABLE_CONTENT)));

  private static final List<HttpStatus> EVERY_OPERATION =
      List.of(UNAUTHORIZED, FORBIDDEN, SERVICE_UNAVAILABLE);

  private static final Map<HttpStatus, String> MEANING =
      Map.of(
          BAD_REQUEST,
          "Malformed or invalid request (VALIDATION_FAILED, IDEMPOTENCY_KEY_MISSING)",
          UNAUTHORIZED,
          "Missing, expired or invalid bearer token (UNAUTHENTICATED)",
          FORBIDDEN,
          "The token lacks the scope this operation needs (ACCESS_DENIED)",
          NOT_FOUND,
          "The resource does not exist, or belongs to someone else",
          CONFLICT,
          "The current state does not allow it (HOLD_NOT_ACTIVE, HOLD_EXPIRED,"
              + " TRANSACTION_ALREADY_REVERSED)",
          UNPROCESSABLE_CONTENT,
          "A business rule declined the request, for example INSUFFICIENT_FUNDS or"
              + " IDEMPOTENCY_KEY_REUSED",
          SERVICE_UNAVAILABLE,
          "Briefly overloaded (TEMPORARILY_UNAVAILABLE); retry with the same Idempotency-Key");

  @Bean
  OpenAPI ledgerOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Ledger Service API")
                .version("v1")
                .description(
                    """
                    Digital wallet on a double-entry ledger. Amounts are integer minor units \
                    (cents) of the given ISO currency. Every POST requires an Idempotency-Key; \
                    errors are RFC 9457 problem details with a stable `code`."""))
        .components(
            new Components()
                .addSecuritySchemes(
                    BEARER,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(
                            "scope `wallet` for customers, `ledger:operator` for operators"))
                .addSchemas(PROBLEM, problemSchema()))
        .addSecurityItem(new SecurityRequirement().addList(BEARER));
  }

  /** springdoc collects tags in a hash set; sorting them keeps the contract independent of it. */
  @Bean
  OpenApiCustomizer tagsInAlphabeticalOrder() {
    return openApi -> {
      if (openApi.getTags() != null) {
        openApi.getTags().sort(Comparator.comparing(tag -> tag.getName()));
      }
    };
  }

  /**
   * The header is optional at binding time only so a missing key yields our own problem code; for
   * clients it is mandatory on every POST.
   */
  @Bean
  OperationCustomizer idempotencyKeyIsRequired() {
    return (operation, handler) -> {
      if (handler.hasMethodAnnotation(PostMapping.class) && operation.getParameters() != null) {
        for (Parameter parameter : operation.getParameters()) {
          if (Idempotency.KEY_HEADER.equals(parameter.getName())) {
            parameter
                .required(true)
                .description(
                    "Client-generated key (1-255 printable ASCII chars). Retrying with the same "
                        + "key and body replays the original result; a different body is rejected.");
          }
        }
      }
      return operation;
    };
  }

  /** Documents the problem responses; a new endpoint must be added to {@link #ERRORS}. */
  @Bean
  OperationCustomizer problemResponses() {
    return (operation, handler) -> {
      List<HttpStatus> specific = ERRORS.get(operation.getOperationId());
      if (specific == null) {
        throw new IllegalStateException(
            "Document the error responses of operation " + operation.getOperationId());
      }
      Stream.concat(specific.stream(), EVERY_OPERATION.stream())
          .forEach(
              status ->
                  operation
                      .getResponses()
                      .addApiResponse(
                          String.valueOf(status.value()),
                          new ApiResponse()
                              .description(MEANING.get(status))
                              .content(
                                  new Content()
                                      .addMediaType(
                                          "application/problem+json",
                                          new MediaType()
                                              .schema(
                                                  new Schema<>()
                                                      .$ref("#/components/schemas/" + PROBLEM))))));
      return operation;
    };
  }

  private static Schema<?> problemSchema() {
    return new ObjectSchema()
        .description("RFC 9457 problem details")
        .addProperty("type", new StringSchema().format("uri"))
        .addProperty("title", new StringSchema())
        .addProperty("status", new IntegerSchema())
        .addProperty("detail", new StringSchema())
        .addProperty("instance", new StringSchema().format("uri-reference"))
        .addProperty(
            "code",
            new StringSchema()
                .description("Stable, machine-readable error code")
                .example("INSUFFICIENT_FUNDS"))
        .addProperty(
            "traceId", new StringSchema().description("Correlates the error with the service logs"))
        .addProperty(
            "errors",
            new ArraySchema()
                .items(
                    new ObjectSchema()
                        .addProperty("field", new StringSchema())
                        .addProperty("message", new StringSchema()))
                .description("Field errors, on validation failures only"));
  }
}
