package ma.antifraud.notification;

import ma.antifraud.consumers.SecurityErrors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class SecurityConfiguration {
    // Alertmanager presents an opaque bearer secret validated before request-body parsing.
    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain webhook(HttpSecurity http, SecurityErrors errors,
            @org.springframework.beans.factory.annotation.Value("${ALERT_WEBHOOK_TOKEN}") String secret) throws Exception {
        if (secret.isBlank()) throw new IllegalArgumentException("Missing alert webhook secret");
        byte[] expected = ("Bearer " + secret).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return http.securityMatcher("/internal/alerts").csrf(c -> c.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
            .authorizeHttpRequests(a -> a.requestMatchers(org.springframework.http.HttpMethod.POST, "/internal/alerts")
                .access((authentication, context) -> {
                    String header = context.getRequest().getHeader("Authorization");
                    boolean matches = header != null && java.security.MessageDigest.isEqual(expected,
                            header.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    return new org.springframework.security.authorization.AuthorizationDecision(matches);
                })
                .anyRequest().denyAll()).build();
    }
    @Bean
    SecurityFilterChain access(HttpSecurity http, JwtAuthenticationConverter converter, SecurityErrors errors) throws Exception {
        return http.csrf(c -> c.disable()).sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(x -> x.authenticationEntryPoint(errors).accessDeniedHandler(errors))
            .oauth2ResourceServer(o -> o.authenticationEntryPoint(errors).accessDeniedHandler(errors)
                .jwt(j -> j.jwtAuthenticationConverter(converter)))
            .authorizeHttpRequests(a -> a.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus").permitAll()
                .requestMatchers("/api/v1/notifications", "/api/v1/notifications/**").hasAnyRole("ADMIN", "ANALYST")
                .anyRequest().denyAll()).build();
    }
}
