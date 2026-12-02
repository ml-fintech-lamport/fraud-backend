package com.fraud.platform.api_gateway.config;

import com.fraud.platform.api_gateway.security.KidAwareReactiveJwtDecoder;
import com.fraud.platform.api_gateway.security.PublicKeyStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Configuration
public class JwtDecoderConfig {

    @Bean
    ReactiveJwtDecoder jwtDecoder(PublicKeyStore store,
                                  @Value("${auth.jwt.issuer}") String issuer,
                                  @Value("${auth.jwt.audience}") String audience) {
        OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),   // émetteur + expiration
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience)));

        Map<String, ReactiveJwtDecoder> byKid = new HashMap<>();
        store.keys().forEach((kid, key) -> {
            NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withPublicKey(key)
                    .signatureAlgorithm(SignatureAlgorithm.RS256)
                    .build();
            decoder.setJwtValidator(validator);
            byKid.put(kid, decoder);
        });
        return new KidAwareReactiveJwtDecoder(byKid);
    }
}