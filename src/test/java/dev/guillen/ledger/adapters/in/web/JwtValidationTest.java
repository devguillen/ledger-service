package dev.guillen.ledger.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.Jwt;

class JwtValidationTest {

  private static final String ISSUER = "https://idp.example";

  /** An empty list must not mean "any audience": the service refuses to start instead. */
  @Test
  void refusesToRunWithoutAnAcceptedAudience() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> JwtValidation.validator(ISSUER, List.of()))
        .withMessageContaining("audience");
  }

  @Test
  void acceptsATokenMintedForThisService() {
    var validator = JwtValidation.validator(ISSUER, List.of("ledger-service"));

    assertThat(validator.validate(token("alice", "ledger-service")).hasErrors()).isFalse();
    assertThat(validator.validate(token("alice", "another-api")).hasErrors()).isTrue();
  }

  /** {@code system} and {@code unknown} are actors only the service itself may record. */
  @ParameterizedTest
  @ValueSource(strings = {"system", "unknown"})
  void noTokenMayClaimAReservedSubject(String subject) {
    var validator = JwtValidation.validator(ISSUER, List.of("ledger-service"));

    assertThat(validator.validate(token(subject, "ledger-service")).hasErrors()).isTrue();
  }

  @Test
  void rejectsATokenWithoutAnExpiry() {
    var validator = JwtValidation.validator(ISSUER, List.of("ledger-service"));
    Jwt noExpiry =
        Jwt.withTokenValue("token")
            .header("alg", "RS256")
            .issuer(ISSUER)
            .subject("alice")
            .audience(List.of("ledger-service"))
            .issuedAt(Instant.parse("2001-01-01T00:00:00Z"))
            .build();

    assertThat(validator.validate(noExpiry).hasErrors()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"JWT", "application/jwt", "at+jwt", "application/at+jwt", "AT+JWT"})
  void acceptsAccessTokenTypes(String type) {
    var validator = JwtValidation.validator(ISSUER, List.of("ledger-service"));

    assertThat(validator.validate(typed("alice", type)).hasErrors()).isFalse();
  }

  @Test
  void acceptsATokenWithoutAType() {
    var validator = JwtValidation.validator(ISSUER, List.of("ledger-service"));

    assertThat(validator.validate(token("alice", "ledger-service")).hasErrors()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"dpop+jwt", "logout+jwt", "secevent+jwt"})
  void rejectsJwtsThatAreNotAccessTokens(String type) {
    var validator = JwtValidation.validator(ISSUER, List.of("ledger-service"));

    assertThat(validator.validate(typed("alice", type)).hasErrors()).isTrue();
  }

  private static Jwt typed(String subject, String type) {
    Instant now = Instant.now();
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .header("typ", type)
        .issuer(ISSUER)
        .subject(subject)
        .audience(List.of("ledger-service"))
        .issuedAt(now)
        .expiresAt(now.plusSeconds(60))
        .build();
  }

  private static Jwt token(String subject, String audience) {
    Instant now = Instant.now();
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .issuer(ISSUER)
        .subject(subject)
        .audience(List.of(audience))
        .issuedAt(now)
        .expiresAt(now.plusSeconds(60))
        .build();
  }
}
