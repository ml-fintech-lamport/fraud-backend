package com.fraud.platform.api_gateway.security;

import com.fraud.platform.api_gateway.web.ErrorWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;

import java.util.List;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    org.springframework.web.cors.reactive.CorsConfigurationSource corsSource(
            @org.springframework.beans.factory.annotation.Value("${GATEWAY_ALLOWED_ORIGINS:}") String configured) {
        var source = new org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource();
        var origins = java.util.Arrays.stream(configured.split(",")).map(String::strip)
                .filter(v -> !v.isEmpty()).toList();
        if (!origins.isEmpty()) {
            for (var origin : origins) {
                var uri = java.net.URI.create(origin);
                if (!List.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null
                        || uri.getRawUserInfo() != null || !uri.getRawPath().isEmpty()
                        || uri.getQuery() != null || uri.getFragment() != null)
                    throw new IllegalArgumentException("Expected exact HTTP(S) CORS origins");
            }
            var cors = new org.springframework.web.cors.CorsConfiguration();
            cors.setAllowedOrigins(origins);
            cors.setAllowedMethods(List.of("GET","POST","PUT","PATCH","OPTIONS"));
            cors.setAllowedHeaders(List.of("Authorization","Content-Type","Idempotency-Key","X-Trace-Id"));
            cors.setExposedHeaders(List.of("X-Trace-Id","X-Served-By","Retry-After"));
            source.registerCorsConfiguration("/api/v1/**", cors);
        }
        return source;
    }

    @Bean
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 1)
    org.springframework.web.server.WebFilter hideInternalWebhook(ErrorWriter errors) {
        return (exchange, chain) -> exchange.getRequest().getPath().value().equals("/internal/alerts")
                ? errors.write(exchange, 404, "NOT_FOUND", "Endpoint not found") : chain.filter(exchange);
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ErrorWriter errors,
            org.springframework.web.cors.reactive.CorsConfigurationSource corsSource) {

        ServerAuthenticationEntryPoint unauthorized = (exchange, ex) ->
                errors.write(exchange, 401, "UNAUTHORIZED", "Authentication required");
        ServerAccessDeniedHandler forbidden = (exchange, ex) ->
                errors.write(exchange, 403, "FORBIDDEN", "Access denied");

        JwtAuthenticationConverter roleConverter = new JwtAuthenticationConverter();
        roleConverter.setJwtGrantedAuthoritiesConverter(jwt -> {
            String role = jwt.getClaimAsString("role");
            return role == null
                    ? List.<GrantedAuthority>of()
                    : List.<GrantedAuthority>of(new SimpleGrantedAuthority("ROLE_" + role));
        });

        return http
                .cors(cors -> cors.configurationSource(corsSource))
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .authorizeExchange(auth -> auth
                        .pathMatchers(HttpMethod.POST, "/api/v1/auth/login", "/api/v1/auth/refresh").permitAll()
                        .pathMatchers("/actuator/health/**", "/actuator/prometheus").permitAll()
                        .pathMatchers("/api/v1/notifications/**").hasAnyRole("ANALYST", "ADMIN")
                        .pathMatchers("/api/v1/audit/**", "/api/v1/simulator/**").hasRole("ADMIN")
                        .pathMatchers("/api/v1/auth/**", "/api/v1/transactions/**",
                                "/api/v1/review-cases/**", "/api/v1/decision-rules/**",
                                "/api/v1/customers/**").authenticated()
                        .anyExchange().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler(forbidden))
                .oauth2ResourceServer(o -> o
                        .authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler(forbidden)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(
                                new ReactiveJwtAuthenticationConverterAdapter(roleConverter))))
                .build();
    }
}
