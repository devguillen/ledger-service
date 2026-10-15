package dev.guillen.ledger.adapters.in.web;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.CONTENT_TOO_LARGE;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import static org.springframework.http.HttpStatus.UNPROCESSABLE_CONTENT;

import dev.guillen.ledger.adapters.in.web.dto.AccountResponse;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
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
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.util.ClassUtils;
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

  /** The problem statuses each operation can answer with, besides 401, 403, 500 and 503. */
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
      List.of(UNAUTHORIZED, FORBIDDEN, INTERNAL_SERVER_ERROR, SERVICE_UNAVAILABLE);

  /** What a 409 means depends on the resource whose state is in the way. */
  private static final Map<String, String> CONFLICT_MEANING =
      Map.of(
          "reverseTransaction",
          "The transaction has already been reversed (TRANSACTION_ALREADY_REVERSED)",
          "captureHold",
          "The hold is no longer active (HOLD_NOT_ACTIVE, HOLD_EXPIRED)",
          "voidHold",
          "The hold is no longer active (HOLD_NOT_ACTIVE, HOLD_EXPIRED)");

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
          UNPROCESSABLE_CONTENT,
          "A business rule declined the request, for example INSUFFICIENT_FUNDS or"
              + " IDEMPOTENCY_KEY_REUSED",
          CONTENT_TOO_LARGE,
          "The request body is larger than the limit, 64 KB by default (CONTENT_TOO_LARGE)",
          INTERNAL_SERVER_ERROR,
          "Unexpected failure (INTERNAL_ERROR); the details are in the logs, under the traceId",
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
                    request bodies are strict JSON (an unknown or repeated field is rejected); \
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

  /**
   * Response fields are required, so generated clients can rely on them, except the record
   * components marked {@code @Nullable}, whose type also admits {@code null} (OpenAPI 3.1). The
   * annotations on the response records are the single source of truth; {@code
   * ContractConformanceIT} checks real responses against the result.
   */
  @Bean
  OpenApiCustomizer responseFieldsAreRequiredUnlessNullable() {
    Map<String, Class<?>> responses = responseRecords();
    return openApi ->
        openApi
            .getComponents()
            .getSchemas()
            .forEach(
                (name, schema) -> {
                  Class<?> type = responses.get(name);
                  if (type != null) {
                    declareRequiredAndNullable(schema, type);
                  }
                });
  }

  private static void declareRequiredAndNullable(Schema<?> schema, Class<?> type) {
    List<String> required = new ArrayList<>();
    for (RecordComponent component : type.getRecordComponents()) {
      Schema<?> property = schema.getProperties().get(component.getName());
      if (property == null) {
        throw new IllegalStateException(
            type.getSimpleName() + "." + component.getName() + " is missing from the document");
      }
      if (component.getAnnotatedType().isAnnotationPresent(Nullable.class)) {
        Set<String> types = new LinkedHashSet<>();
        if (property.getTypes() != null) {
          types.addAll(property.getTypes());
        } else if (property.getType() != null) {
          types.add(property.getType());
        }
        types.add("null");
        property.setTypes(types);
      } else {
        required.add(component.getName());
      }
    }
    schema.setRequired(required);
  }

  /** The response records of the API, by simple name (the name of their schema). */
  private static Map<String, Class<?>> responseRecords() {
    var scanner =
        new ClassPathScanningCandidateComponentProvider(false) {
          @Override
          protected boolean isCandidateComponent(AnnotatedBeanDefinition definition) {
            return definition.getMetadata().isIndependent();
          }
        };
    scanner.addIncludeFilter(
        (reader, factory) -> reader.getClassMetadata().getClassName().endsWith("Response"));
    Map<String, Class<?>> records = new HashMap<>();
    for (var candidate : scanner.findCandidateComponents(AccountResponse.class.getPackageName())) {
      Class<?> type =
          ClassUtils.resolveClassName(
              candidate.getBeanClassName(), OpenApiConfig.class.getClassLoader());
      if (type.isRecord()) {
        records.put(type.getSimpleName(), type);
      }
    }
    return records;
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
                    "Client-generated key (1-255 printable ASCII chars), sent once. Retrying with"
                        + " the same key and body replays the original result; a different body is"
                        + " rejected.");
          }
        }
      }
      return operation;
    };
  }

  /**
   * Documents the problem responses and the response headers; a new endpoint must be added to
   * {@link #ERRORS}.
   */
  @Bean
  OperationCustomizer documentedResponses() {
    return (operation, handler) -> {
      String id = operation.getOperationId();
      List<HttpStatus> specific = ERRORS.get(id);
      if (specific == null) {
        throw new IllegalStateException("Document the error responses of operation " + id);
      }
      boolean post = handler.hasMethodAnnotation(PostMapping.class);
      Stream.concat(
              Stream.concat(specific.stream(), EVERY_OPERATION.stream()),
              post ? Stream.of(CONTENT_TOO_LARGE) : Stream.empty())
          .forEach(
              status ->
                  operation
                      .getResponses()
                      .addApiResponse(String.valueOf(status.value()), problem(id, status)));
      if (post) {
        operation.getResponses().forEach(OpenApiConfig::describeSuccessHeaders);
      }
      return operation;
    };
  }

  private static ApiResponse problem(String operationId, HttpStatus status) {
    String meaning = status == CONFLICT ? CONFLICT_MEANING.get(operationId) : MEANING.get(status);
    if (meaning == null) {
      throw new IllegalStateException(
          "Describe what " + status.value() + " means for operation " + operationId);
    }
    ApiResponse response =
        new ApiResponse()
            .description(meaning)
            .content(
                new Content()
                    .addMediaType(
                        "application/problem+json",
                        new MediaType()
                            .schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM))));
    if (status == SERVICE_UNAVAILABLE) {
      response.addHeaderObject(
          HttpHeaders.RETRY_AFTER,
          header("Seconds to wait before retrying", new IntegerSchema()).required(true));
    }
    return response;
  }

  private static void describeSuccessHeaders(String status, ApiResponse response) {
    if (!status.startsWith("2")) {
      return;
    }
    response.addHeaderObject(
        Idempotency.REPLAYED_HEADER,
        header(
            "`true` when this is the stored result of an earlier request with the same"
                + " Idempotency-Key; absent otherwise",
            new StringSchema()));
    if (status.equals("201")) {
      response.addHeaderObject(
          HttpHeaders.LOCATION,
          header("Where to read the created resource", new StringSchema().format("uri-reference"))
              .required(true));
    }
  }

  private static Header header(String description, Schema<?> schema) {
    return new Header().description(description).schema(schema);
  }

  private static Schema<?> problemSchema() {
    return new ObjectSchema()
        .required(List.of("type", "title", "status", "detail", "code"))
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
