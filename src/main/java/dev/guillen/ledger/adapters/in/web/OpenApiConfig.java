package dev.guillen.ledger.adapters.in.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.PostMapping;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

  private static final String BEARER = "bearer-jwt";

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
                            "scope `wallet` for customers, `ledger:operator` for operators")))
        .addSecurityItem(new SecurityRequirement().addList(BEARER));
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
}
