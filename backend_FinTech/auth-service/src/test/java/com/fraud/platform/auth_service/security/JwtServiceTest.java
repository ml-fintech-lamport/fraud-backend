package com.fraud.platform.auth_service.security;

import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.User;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class JwtServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");

    @Test
    void tokenIsSignedWithRs256AndCarriesTheExpectedClaims() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        JwtService service = new JwtService((RSAPrivateKey) pair.getPrivate(), "k1",
                "fraud-auth", "fraud-platform", Duration.ofMinutes(15),
                Clock.fixed(NOW, ZoneOffset.UTC));
        User admin = new User("admin@bank.internal", "hash", Role.ADMIN);
        ReflectionTestUtils.setField(admin, "id", 7L);

        SignedJWT jwt = SignedJWT.parse(service.generateAccessToken(admin));

        assertThat(jwt.verify(new RSASSAVerifier((RSAPublicKey) pair.getPublic()))).isTrue();
        assertThat(jwt.getHeader().getAlgorithm().getName()).isEqualTo("RS256");
        assertThat(jwt.getHeader().getKeyID()).isEqualTo("k1");
        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("7");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("role")).isEqualTo("ADMIN");
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("fraud-auth");
        assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("fraud-platform");
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().toInstant())
                .isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }
}