package com.fraud.platform.customer_service;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TokenSecurityTest extends AbstractApiTest {

    private static JWTClaimsSet adminClaims() {
        return new JWTClaimsSet.Builder()
                .issuer("fraud-auth")
                .audience("fraud-platform")
                .subject("1")
                .claim("role", "ADMIN")
                .claim("email", "attaquant@evil.test")
                .issueTime(new Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .jwtID(UUID.randomUUID().toString())
                .build();
    }

    @Test
    void token_signed_with_the_attackers_own_key_is_rejected() throws Exception {
        // tout est « correct » (iss, aud, role ADMIN, kid k1) SAUF la clé qui signe
        RSAKey attacker = new RSAKeyGenerator(2048).keyID("k1").generate();
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), adminClaims());
        jwt.sign(new RSASSASigner(attacker));

        mvc.perform(get(URL).header("Authorization", "Bearer " + jwt.serialize()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unsigned_token_with_alg_none_is_rejected() throws Exception {
        String unsigned = new PlainJWT(adminClaims()).serialize();   // "alg": "none"

        mvc.perform(get(URL).header("Authorization", "Bearer " + unsigned))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void garbage_bearer_value_is_rejected() throws Exception {
        mvc.perform(get(URL).header("Authorization", "Bearer pas.un.jeton"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void health_probe_is_public_but_other_actuator_endpoints_are_not() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
    }
}