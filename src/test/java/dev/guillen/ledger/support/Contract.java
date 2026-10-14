package dev.guillen.ledger.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The published API contract, {@code docs/openapi.json}, checked against real responses: the status
 * must be documented for the operation, the content type must match, and the body must conform to
 * the schema (required properties present, no undocumented ones, {@code null} only where allowed,
 * types and formats as declared). It understands the subset of JSON Schema the contract uses.
 */
public final class Contract {

  private static final JsonNode DOCUMENT = load();

  private Contract() {}

  public static void assertConforms(HttpMethod method, String pathTemplate, Api.Response response) {
    String operationName = method + " " + pathTemplate;
    JsonNode operation =
        DOCUMENT.path("paths").path(pathTemplate).path(method.name().toLowerCase(Locale.ROOT));
    assertThat(operation.isMissingNode()).as(operationName + " is in the contract").isFalse();
    JsonNode documented = operation.path("responses").path(String.valueOf(response.status()));
    assertThat(documented.isMissingNode())
        .as(operationName + " documents status " + response.status())
        .isFalse();

    documented
        .path("headers")
        .properties()
        .forEach(
            header -> {
              if (header.getValue().path("required").asBoolean(false)) {
                assertThat(response.headers().getFirst(header.getKey()))
                    .as(
                        operationName
                            + " "
                            + response.status()
                            + " sends header "
                            + header.getKey())
                    .isNotNull();
              }
            });

    JsonNode content = documented.path("content");
    if (content.isMissingNode() || content.isEmpty()) {
      assertThat(response.body().isEmpty()).as(operationName + " has no documented body").isTrue();
      return;
    }
    MediaType actualType = response.headers().getContentType();
    assertThat(actualType).as(operationName + " Content-Type").isNotNull();
    String mediaType = actualType.getType() + "/" + actualType.getSubtype();
    assertThat(content.has(mediaType))
        .as(operationName + " " + response.status() + " documents " + mediaType)
        .isTrue();

    List<String> violations = new ArrayList<>();
    validate(response.body(), content.path(mediaType).path("schema"), "$", violations);
    assertThat(violations)
        .as(
            operationName
                + " "
                + response.status()
                + " conforms to its schema; body: "
                + response.body())
        .isEmpty();
  }

  private static void validate(
      JsonNode value, JsonNode schema, String at, List<String> violations) {
    if (schema.has("$ref")) {
      schema = resolve(schema.get("$ref").asString());
    }
    Set<String> types = types(schema);
    if (value.isNull()) {
      if (!types.isEmpty() && !types.contains("null")) {
        violations.add(at + " is null, but its type is " + types);
      }
      return;
    }
    String actual = typeOf(value);
    if (actual.equals("integer") && types.contains("number")) {
      actual = "number"; // JSON Schema: every integer is a number
    }
    if (!types.isEmpty() && !types.contains(actual)) {
      violations.add(at + " is " + actual + ", but its type is " + types);
      return;
    }
    switch (actual) {
      case "object" -> validateObject(value, schema, at, violations);
      case "array" -> {
        int index = 0;
        for (JsonNode item : value) {
          validate(item, schema.path("items"), at + "[" + index++ + "]", violations);
        }
      }
      case "string" ->
          validateFormat(value.asString(), schema.path("format").asString(""), at, violations);
      default -> {}
    }
  }

  private static void validateObject(
      JsonNode value, JsonNode schema, String at, List<String> violations) {
    JsonNode properties = schema.path("properties");
    for (JsonNode required : schema.path("required")) {
      if (!value.has(required.asString())) {
        violations.add(at + " lacks the required property " + required.asString());
      }
    }
    if (properties.isMissingNode()) {
      return; // a free-form object
    }
    for (String name : value.propertyNames()) {
      if (!properties.has(name)) {
        violations.add(at + "." + name + " is not in the contract");
      } else {
        validate(value.get(name), properties.get(name), at + "." + name, violations);
      }
    }
  }

  private static void validateFormat(
      String value, String format, String at, List<String> violations) {
    try {
      switch (format) {
        case "uuid" -> UUID.fromString(value);
        case "date-time" -> OffsetDateTime.parse(value);
        default -> {}
      }
    } catch (RuntimeException e) {
      violations.add(at + " = '" + value + "' is not a valid " + format);
    }
  }

  private static Set<String> types(JsonNode schema) {
    Set<String> types = new LinkedHashSet<>();
    JsonNode type = schema.path("type");
    if (type.isArray()) {
      type.forEach(t -> types.add(t.asString()));
    } else if (type.isString()) {
      types.add(type.asString());
    }
    return types;
  }

  private static String typeOf(JsonNode value) {
    if (value.isObject()) {
      return "object";
    }
    if (value.isArray()) {
      return "array";
    }
    if (value.isIntegralNumber()) {
      return "integer";
    }
    if (value.isNumber()) {
      return "number";
    }
    if (value.isBoolean()) {
      return "boolean";
    }
    return "string";
  }

  private static JsonNode resolve(String ref) {
    String prefix = "#/components/schemas/";
    assertThat(ref).startsWith(prefix);
    JsonNode schema =
        DOCUMENT.path("components").path("schemas").path(ref.substring(prefix.length()));
    assertThat(schema.isMissingNode()).as(ref + " exists").isFalse();
    return schema;
  }

  private static JsonNode load() {
    try {
      return JsonMapper.builder()
          .build()
          .readTree(Files.readString(Path.of("docs", "openapi.json"), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new IllegalStateException("docs/openapi.json cannot be read", e);
    }
  }
}
