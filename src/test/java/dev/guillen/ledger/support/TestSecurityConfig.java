package dev.guillen.ledger.support;

import dev.guillen.ledger.adapters.in.web.JwtValidation;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Verifies {@link TestJwts} signatures with the test key, then applies the production validation
 * rules unchanged (expiry, issuer, audience, subject). The accepted audiences come from the same
 * property the production decoder reads, so its default is under test too.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestSecurityConfig {

  @Bean
  @Primary
  JwtDecoder testJwtDecoder(OAuth2ResourceServerProperties properties) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(TestJwts.publicKey()).build();
    decoder.setJwtValidator(
        JwtValidation.validator(TestJwts.ISSUER, properties.getJwt().getAudiences()));
    return decoder;
  }
}
