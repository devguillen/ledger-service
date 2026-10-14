package dev.guillen.ledger.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/** Mints real RS256-signed JWTs that the service validates exactly like production tokens. */
public final class TestJwts {

  public static final String ISSUER = "https://test-issuer";
  public static final String AUDIENCE = "ledger-service";
  public static final String WALLET = "wallet";
  public static final String OPERATOR = "ledger:operator";

  private static final KeyPair KEYS = generate();
  private static final KeyPair OTHER_KEYS = generate();

  private TestJwts() {}

  public static RSAPublicKey publicKey() {
    return (RSAPublicKey) KEYS.getPublic();
  }

  /** A token for a fresh, unique customer. */
  public static String wallet() {
    return token("user-" + UUID.randomUUID(), WALLET);
  }

  public static String operator() {
    return token("operator-" + UUID.randomUUID(), OPERATOR);
  }

  public static String token(String subject, String scope) {
    return sign(KEYS, claims(subject, scope, ISSUER, AUDIENCE, inFiveMinutes()));
  }

  public static String expiredToken(String subject, String scope) {
    return sign(
        KEYS, claims(subject, scope, ISSUER, AUDIENCE, Instant.now().minus(Duration.ofMinutes(5))));
  }

  public static String tokenWithIssuer(String subject, String scope, String issuer) {
    return sign(KEYS, claims(subject, scope, issuer, AUDIENCE, inFiveMinutes()));
  }

  /** A token the same issuer minted for a different service. */
  public static String tokenForAudience(String subject, String scope, String audience) {
    return sign(KEYS, claims(subject, scope, ISSUER, audience, inFiveMinutes()));
  }

  /** A token without an {@code exp} claim, which would otherwise never expire. */
  public static String tokenWithoutExpiry(String subject, String scope) {
    JWTClaimsSet claims = claims(subject, scope, ISSUER, AUDIENCE, inFiveMinutes());
    return sign(KEYS, new JWTClaimsSet.Builder(claims).expirationTime(null).build());
  }

  /** A token whose JOSE header declares {@code typ}, e.g. {@code at+jwt} (RFC 9068). */
  public static String tokenWithType(String subject, String scope, String type) {
    return sign(
        KEYS,
        new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType(type)).build(),
        claims(subject, scope, ISSUER, AUDIENCE, inFiveMinutes()));
  }

  public static String tokenSignedByAnotherKey(String subject, String scope) {
    return sign(OTHER_KEYS, claims(subject, scope, ISSUER, AUDIENCE, inFiveMinutes()));
  }

  /** Reads the subject back out of a token minted here (no verification needed in tests). */
  public static String subjectOf(String token) {
    try {
      return SignedJWT.parse(token).getJWTClaimsSet().getSubject();
    } catch (java.text.ParseException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static Instant inFiveMinutes() {
    return Instant.now().plus(Duration.ofMinutes(5));
  }

  private static JWTClaimsSet claims(
      String subject, String scope, String issuer, String audience, Instant expiry) {
    var builder =
        new JWTClaimsSet.Builder()
            .subject(subject)
            .issuer(issuer)
            .audience(audience)
            .issueTime(Date.from(Instant.now().minusSeconds(60)))
            .expirationTime(Date.from(expiry));
    if (scope != null) {
      builder.claim("scope", scope);
    }
    return builder.build();
  }

  private static String sign(KeyPair keys, JWTClaimsSet claims) {
    return sign(keys, new JWSHeader(JWSAlgorithm.RS256), claims);
  }

  private static String sign(KeyPair keys, JWSHeader header, JWTClaimsSet claims) {
    try {
      var jwt = new SignedJWT(header, claims);
      jwt.sign(new RSASSASigner(keys.getPrivate()));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  private static KeyPair generate() {
    try {
      var generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      return generator.generateKeyPair();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
