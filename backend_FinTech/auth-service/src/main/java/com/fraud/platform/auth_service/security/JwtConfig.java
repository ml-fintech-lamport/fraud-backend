package com.fraud.platform.auth_service.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;

@Configuration
class JwtConfig {

    @Bean
    JwtService jwtService(@Value("${auth.jwt.private-key-path}") String privateKeyPath,
                          @Value("${auth.jwt.active-kid}") String kid,
                          @Value("${auth.jwt.issuer}") String issuer,
                          @Value("${auth.jwt.audience}") String audience,
                          @Value("${auth.jwt.access-ttl-minutes}") long ttlMinutes,
                          Clock clock) {
        return new JwtService(PemKeys.loadPrivateKey(Path.of(privateKeyPath)),
                kid, issuer, audience, Duration.ofMinutes(ttlMinutes), clock);
    }
}