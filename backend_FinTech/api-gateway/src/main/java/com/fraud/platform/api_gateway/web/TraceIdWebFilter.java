package com.fraud.platform.api_gateway.web;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

import java.util.UUID;
import java.util.regex.Pattern;
import java.util.List;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdWebFilter implements WebFilter {

    public static final String HEADER = "X-Trace-Id";
    public static final String ATTRIBUTE = "traceId";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(HEADER);
        String traceId = (incoming != null && VALID.matcher(incoming).matches())
                ? incoming
                : UUID.randomUUID().toString();

        exchange.getResponse().getHeaders().set(HEADER, traceId);
        exchange.getAttributes().put(ATTRIBUTE, traceId);

        ServerWebExchange cleaned = exchange.mutate().request(request -> request.headers(headers -> {
            // GW-R5 : aucun en-tête d'identité envoyé par le client ne doit atteindre un service
            List<String> identityHeaders = headers.headerNames().stream()
                    .filter(name -> name.regionMatches(true, 0, "X-User-", 0, 7))
                    .toList();
            identityHeaders.forEach(headers::remove);
            headers.set(HEADER, traceId);
        })).build();

        return chain.filter(cleaned);
    }
}