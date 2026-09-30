package dev.guillen.ledger.adapters.in.web;

import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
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
                auth.requestMatchers(
                        "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error")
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
                    .jwt(jwt -> jwt.jwtAuthenticationConverter(SecurityConfig::authenticate))
                    .authenticationEntryPoint(problemEntryPoint)
                    .accessDeniedHandler(problemAccessDeniedHandler))
        .exceptionHandling(
            exceptions ->
                exceptions
                    .authenticationEntryPoint(problemEntryPoint)
                    .accessDeniedHandler(problemAccessDeniedHandler));
    return http.build();
  }

  private static final JwtAuthenticationConverter SCOPES = new JwtAuthenticationConverter();
  private static final int MAX_SUBJECT_LENGTH = 255;

  /**
   * The subject becomes the account owner and idempotency scope, so a token without a usable one is
   * rejected as unauthenticated rather than failing later.
   */
  static AbstractAuthenticationToken authenticate(Jwt jwt) {
    String subject = jwt.getSubject();
    if (subject == null
        || subject.isBlank()
        || subject.length() > MAX_SUBJECT_LENGTH
        || subject.chars().anyMatch(Character::isISOControl)) {
      throw new InvalidBearerTokenException("The token subject is missing or invalid");
    }
    return SCOPES.convert(jwt);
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
