package dev.guillen.ledger.support;

import dev.guillen.ledger.adapters.in.web.JwtValidation;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Verifies {@link TestJwts} signatures with the test key, then applies the production validation
 * rules unchanged (expiry, issuer, audience, subject).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestSecurityConfig {

  @Bean
  @Primary
  JwtDecoder testJwtDecoder() {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(TestJwts.publicKey()).build();
    decoder.setJwtValidator(JwtValidation.validator(TestJwts.ISSUER, List.of(TestJwts.AUDIENCE)));
    return decoder;
  }
}
