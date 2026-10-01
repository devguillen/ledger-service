package dev.guillen.ledger.adapters.in.web;

import dev.guillen.ledger.domain.Actor;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;

/**
 * Every rule an access token must pass, in one place, used by the production decoder and by the
 * tests alike (which differ only in where the signing keys come from).
 */
public final class JwtValidation {

  private static final int MAX_SUBJECT_LENGTH = 255;

  private JwtValidation() {}

  /**
   * Spring Security's own checks for an issuer (expiry, not-before, issuer, certificate binding),
   * plus two of ours:
   *
   * <ul>
   *   <li>the audience: the token must be meant for this service. An empty list is rejected rather
   *       than read as "any audience", so a missing setting stops the service instead of silently
   *       switching the check off;
   *   <li>a usable subject: it becomes the account owner, the idempotency scope and the actor in
   *       the audit trail. The actors the service records for itself ({@code system}, {@code
   *       unknown}) are reserved, so no token may claim them.
   * </ul>
   */
  public static OAuth2TokenValidator<Jwt> validator(String issuer, Collection<String> audiences) {
    Objects.requireNonNull(issuer, "issuer");
    if (audiences == null || audiences.isEmpty()) {
      throw new IllegalArgumentException(
          "At least one accepted audience is required; without one, tokens minted for any other"
              + " service would be accepted");
    }
    List<String> accepted = List.copyOf(audiences);
    return new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(issuer),
        new JwtClaimValidator<Collection<String>>(
            JwtClaimNames.AUD, aud -> aud != null && aud.stream().anyMatch(accepted::contains)),
        new JwtClaimValidator<String>(JwtClaimNames.SUB, JwtValidation::isUsableSubject));
  }

  static boolean isUsableSubject(String subject) {
    return subject != null
        && !subject.isBlank()
        && subject.length() <= MAX_SUBJECT_LENGTH
        && subject.chars().noneMatch(Character::isISOControl)
        && !Actor.isReserved(subject);
  }
}
