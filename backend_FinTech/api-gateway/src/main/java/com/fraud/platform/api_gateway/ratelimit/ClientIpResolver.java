package com.fraud.platform.api_gateway.ratelimit;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.regex.Pattern;

@Component
public class ClientIpResolver {

    private static final Pattern IP_LIKE = Pattern.compile("^[0-9a-fA-F:.]{2,45}$");

    private final int trustedProxies;

    public ClientIpResolver(RateLimitProperties props) {
        this.trustedProxies = props.trustedProxies();
    }

    public String resolve(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        String peer = (remote != null && remote.getAddress() != null)
                ? remote.getAddress().getHostAddress()
                : "unknown";

        List<String> header = exchange.getRequest().getHeaders().get("X-Forwarded-For");
        if (trustedProxies <= 0 || header == null || header.isEmpty()) {
            return peer;
        }
        String[] hops = String.join(",", header).split(",");
        int index = hops.length - trustedProxies;
        if (index < 0) {
            return peer;   // moins de sauts que prévu : en-tête incomplet ou falsifié
        }
        String candidate = hops[index].trim();
        return IP_LIKE.matcher(candidate).matches() ? candidate : peer;
    }
}