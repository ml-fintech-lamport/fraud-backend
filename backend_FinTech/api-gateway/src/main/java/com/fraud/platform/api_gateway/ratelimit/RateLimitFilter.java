package com.fraud.platform.api_gateway.ratelimit;

import com.fraud.platform.api_gateway.web.ErrorWriter;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

@Component
@Order(-50)   // après la sécurité (-100) : l'utilisateur est alors connu
public class RateLimitFilter implements WebFilter {

    private static final PathPattern API = PathPatternParser.defaultInstance.parse("/api/v1/**");

    private final RateLimiter limiter;
    private final RateLimitProperties props;
    private final ErrorWriter errors;

    public RateLimitFilter(RateLimiter limiter, RateLimitProperties props, ErrorWriter errors) {
        this.limiter = limiter;
        this.props = props;
        this.errors = errors;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!API.matches(exchange.getRequest().getPath().pathWithinApplication())) {
            return chain.filter(exchange);
        }
        return ReactiveSecurityContextHolder.getContext()
                .mapNotNull(SecurityContext::getAuthentication)
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(authentication -> check((JwtAuthenticationToken) authentication))
                .defaultIfEmpty(0L)
                .flatMap(retryAfter -> retryAfter == 0
                        ? chain.filter(exchange)
                        : tooManyRequests(exchange, retryAfter));
    }

    private long check(JwtAuthenticationToken authentication) {
        boolean system = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_SYSTEM"));
        int limit = system ? props.systemPerMinute() : props.perMinute();
        return limiter.check("user:" + authentication.getToken().getSubject(), limit);
    }

    private Mono<Void> tooManyRequests(ServerWebExchange exchange, long retryAfter) {
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfter));
        return errors.write(exchange, 429, "RATE_LIMITED", "Too many requests");
    }
}