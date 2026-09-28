package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.application.Caller;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

final class Callers {

  private Callers() {}

  static Caller from(JwtAuthenticationToken authentication) {
    boolean operator =
        authentication.getAuthorities().stream()
            .anyMatch(authority -> SecurityConfig.OPERATOR.equals(authority.getAuthority()));
    return new Caller(authentication.getToken().getSubject(), operator);
  }
}
