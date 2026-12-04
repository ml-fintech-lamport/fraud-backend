package ma.antifraud.risk;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import ma.antifraud.risk.web.SecurityErrors;

@Configuration
@EnableMethodSecurity
class SecurityConfiguration {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationConverter converter, SecurityErrors errors) throws Exception {
        return http.csrf(csrf -> csrf.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
            .oauth2ResourceServer(o -> o.authenticationEntryPoint(errors).accessDeniedHandler(errors)
                .jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus").permitAll()

                .requestMatchers(org.springframework.http.HttpMethod.POST, "/internal/risk/assess").hasRole("SERVICE")
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/review-cases", "/api/v1/review-cases/*", "/api/v1/decision-rules").hasAnyRole("ANALYST", "ADMIN")
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/review-cases/*/claim").hasRole("ANALYST")
                .requestMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/review-cases/*").hasRole("ANALYST")
                .requestMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/decision-rules").hasRole("ADMIN")
                .anyRequest().denyAll()).build();
    }
}
