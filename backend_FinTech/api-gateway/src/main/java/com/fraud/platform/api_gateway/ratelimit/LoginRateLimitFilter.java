package com.fraud.platform.api_gateway.ratelimit;

import com.fraud.platform.api_gateway.web.ErrorWriter;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.util.List;

@Component
@Order(-200)   // avant la sécurité (-100) : on freine l'attaquant avant tout traitement du jeton
public class LoginRateLimitFilter implements WebFilter {

    private static final List<PathPattern> LOGIN_PATHS = List.of(
            PathPatternParser.defaultInstance.parse("/api/v1/auth/login"),
            PathPatternParser.defaultInstance.parse("/api/v1/auth/refresh"));

    private final RateLimiter limiter;
    private final ClientIpResolver ipResolver;
    private final RateLimitProperties props;
    private final ErrorWriter errors;

    public LoginRateLimitFilter(RateLimiter limiter, ClientIpResolver ipResolver,
                                RateLimitProperties props, ErrorWriter errors) {
        this.limiter = limiter;
        this.ipResolver = ipResolver;
        this.props = props;
        this.errors = errors;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        var request = exchange.getRequest();
        boolean isLogin = request.getMethod() == HttpMethod.POST
                && LOGIN_PATHS.stream().anyMatch(p -> p.matches(request.getPath().pathWithinApplication()));
        if (!isLogin) {
            return chain.filter(exchange);
        }
        long retryAfter = limiter.check("login:" + ipResolver.resolve(exchange), props.loginPerMinute());
        if (retryAfter == 0) {
            return chain.filter(exchange);
        }
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfter));
        return errors.write(exchange, 429, "RATE_LIMITED", "Too many requests");
    }
}