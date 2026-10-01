package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.domain.Actor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;

/**
 * Every rule an access token must pass, in one place, used by the production decoder and by the
 * tests alike (which differ only in where the signing keys come from).
 */
public final class JwtValidation {

  private static final int MAX_SUBJECT_LENGTH = 255;

  private JwtValidation() {}

  /**
   * Expiry and not-before, issuer, audience (the token must be meant for this service) and a usable
   * subject: the subject becomes the account owner, the idempotency scope and the actor in the
   * audit trail. {@code system} is reserved for the service's own jobs, so no token may claim it.
   */
  public static OAuth2TokenValidator<Jwt> validator(String issuer, Collection<String> audiences) {
    Objects.requireNonNull(issuer, "issuer");
    List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
    validators.add(new JwtTimestampValidator());
    validators.add(new JwtIssuerValidator(issuer));
    if (!audiences.isEmpty()) {
      List<String> accepted = List.copyOf(audiences);
      validators.add(
          new JwtClaimValidator<Collection<String>>(
              JwtClaimNames.AUD, aud -> aud != null && aud.stream().anyMatch(accepted::contains)));
    }
    validators.add(
        new JwtClaimValidator<String>(JwtClaimNames.SUB, JwtValidation::isUsableSubject));
    return new DelegatingOAuth2TokenValidator<>(validators);
  }

  static boolean isUsableSubject(String subject) {
    return subject != null
        && !subject.isBlank()
        && subject.length() <= MAX_SUBJECT_LENGTH
        && subject.chars().noneMatch(Character::isISOControl)
        && !subject.equals(Actor.SYSTEM.subject());
  }
}
