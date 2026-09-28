package dev.guillen.ledger.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Validates tokens from {@link TestJwts} with the same rules as production: signature, expiry,
 * issuer.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestSecurityConfig {

  @Bean
  JwtDecoder jwtDecoder() {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(TestJwts.publicKey()).build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(TestJwts.ISSUER));
    return decoder;
  }
}
