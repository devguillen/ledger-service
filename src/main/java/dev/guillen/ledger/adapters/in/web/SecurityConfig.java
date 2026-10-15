package dev.guillen.ledger.adapters.in.web;

import jakarta.servlet.DispatcherType;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * Stateless OAuth2 resource server. Scopes gate endpoints coarsely; account ownership is enforced
 * by the application layer.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

  static final String WALLET = "SCOPE_wallet";
  static final String OPERATOR = "SCOPE_ledger:operator";

  /**
   * Actuator endpoints (health probes, Prometheus scrape) are served on the management port, which
   * is exposed only inside the cluster network, so they need no token.
   */
  @Bean
  @Order(1)
  SecurityFilterChain managementSecurity(HttpSecurity http) throws Exception {
    return http.securityMatcher(EndpointRequest.toAnyEndpoint())
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .csrf(csrf -> csrf.disable())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain apiSecurity(
      HttpSecurity http,
      AuthenticationEntryPoint problemEntryPoint,
      AccessDeniedHandler problemAccessDeniedHandler)
      throws Exception {
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth ->
                // The container's error dispatch renders a failure that already happened (a
                // firewall rejection, say), so it needs no token; a request for /error itself
                // is an ordinary request.
                auth.dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/v1/deposits")
                    .hasAuthority(OPERATOR)
                    .requestMatchers(HttpMethod.POST, "/v1/transactions/*/reversal")
                    .hasAuthority(OPERATOR)
                    .requestMatchers("/v1/holds", "/v1/holds/**")
                    .hasAuthority(OPERATOR)
                    // Everything else, including unknown routes, needs a ledger scope: anonymous
                    // callers get 401, authorized callers reach MVC (404 for unknown routes).
                    .anyRequest()
                    .hasAnyAuthority(WALLET, OPERATOR))
        .oauth2ResourceServer(
            oauth ->
                oauth
                    .jwt(Customizer.withDefaults())
                    .authenticationEntryPoint(problemEntryPoint)
                    .accessDeniedHandler(problemAccessDeniedHandler))
        .exceptionHandling(
            exceptions ->
                exceptions
                    .authenticationEntryPoint(problemEntryPoint)
                    .accessDeniedHandler(problemAccessDeniedHandler));
    return http.build();
  }

  /**
   * Keys come from the identity provider's JWK set; every other rule (expiry, issuer, audience,
   * subject) is ours, in {@link JwtValidation}, so tests exercise the exact production checks.
   */
  @Bean
  JwtDecoder jwtDecoder(OAuth2ResourceServerProperties properties) {
    OAuth2ResourceServerProperties.Jwt jwt = properties.getJwt();
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwt.getJwkSetUri()).build();
    decoder.setJwtValidator(JwtValidation.validator(jwt.getIssuerUri(), jwt.getAudiences()));
    return decoder;
  }

  @Bean
  AuthenticationEntryPoint problemEntryPoint(ProblemResponseWriter writer) {
    var bearer = new BearerTokenAuthenticationEntryPoint();
    return (request, response, exception) -> {
      bearer.commence(request, response, exception); // sets the WWW-Authenticate challenge
      writer.write(
          response, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "A valid bearer token is required");
    };
  }

  @Bean
  AccessDeniedHandler problemAccessDeniedHandler(ProblemResponseWriter writer) {
    return (request, response, exception) ->
        writer.write(
            response,
            HttpStatus.FORBIDDEN,
            "ACCESS_DENIED",
            "The token lacks the scope required for this operation");
  }
}
