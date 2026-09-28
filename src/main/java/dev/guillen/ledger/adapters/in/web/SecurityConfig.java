package dev.guillen.ledger.adapters.in.web;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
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

  @Bean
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
                    .requestMatchers("/v1/**")
                    .hasAnyAuthority(WALLET, OPERATOR)
                    .anyRequest()
                    .denyAll())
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
