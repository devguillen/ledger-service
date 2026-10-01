package dev.guillen.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.guillen.ledger.support.Api;
import dev.guillen.ledger.support.IntegrationTest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The API contract is versioned in {@code docs/openapi.json}, so every API change shows up as a
 * diff of that file in code review, and an unintended change fails the build.
 */
class OpenApiContractIT extends IntegrationTest {

  private static final Path CONTRACT = Path.of("docs", "openapi.json");
  private static final Path ACTUAL = Path.of("build", "openapi.actual.json");

  private static final String REGENERATE =
      "UPDATE_OPENAPI=true ./gradlew test --tests '*OpenApiContractIT'";

  private static final JsonMapper CANONICAL =
      JsonMapper.builder()
          .enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
          .enable(SerializationFeature.INDENT_OUTPUT)
          .build();

  @Test
  void theServedApiMatchesThePublishedContract() throws IOException {
    Api.Response docs = api().get("/v3/api-docs", null);
    assertThat(docs.status()).isEqualTo(200);
    ObjectNode served = (ObjectNode) docs.body();
    served.remove("servers"); // the random port of this test server
    // The pretty printer ends lines with the platform separator; the contract always uses \n.
    String actual = CANONICAL.writeValueAsString(served).replace("\r\n", "\n") + "\n";

    if ("true".equals(System.getenv("UPDATE_OPENAPI"))) {
      Files.writeString(CONTRACT, actual, StandardCharsets.UTF_8);
      return;
    }

    assertThat(CONTRACT).as("docs/openapi.json is missing; create it with " + REGENERATE).exists();
    String published = Files.readString(CONTRACT, StandardCharsets.UTF_8).replace("\r\n", "\n");
    if (!actual.equals(published)) {
      Files.createDirectories(ACTUAL.getParent());
      Files.writeString(ACTUAL, actual, StandardCharsets.UTF_8);
    }
    assertThat(actual)
        .as(
            "The API no longer matches docs/openapi.json (the served document is in "
                + ACTUAL
                + "). If the change is intended, regenerate the contract with "
                + REGENERATE
                + " and commit it.")
        .isEqualTo(published);
  }
}
