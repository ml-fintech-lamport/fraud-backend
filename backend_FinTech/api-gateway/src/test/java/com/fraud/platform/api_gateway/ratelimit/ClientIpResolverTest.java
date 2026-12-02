package com.fraud.platform.api_gateway.ratelimit;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    private static MockServerWebExchange exchange(String forwardedFor) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.post("/api/v1/auth/login")
                .remoteAddress(new InetSocketAddress("10.0.0.1", 5555));
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        return MockServerWebExchange.from(request);
    }

    private static ClientIpResolver resolver(int trustedProxies) {
        return new ClientIpResolver(new RateLimitProperties(120, 1200, 10, trustedProxies));
    }

    @Test
    void with_one_trusted_proxy_the_value_added_by_the_proxy_is_used_not_the_forged_one() {
        // le client a menti (1.2.3.4), l'Ingress a ajouté la vraie adresse à la fin
        assertThat(resolver(1).resolve(exchange("1.2.3.4, 203.0.113.9"))).isEqualTo("203.0.113.9");
    }

    @Test
    void without_trusted_proxy_the_header_is_ignored_completely() {
        assertThat(resolver(0).resolve(exchange("1.2.3.4"))).isEqualTo("10.0.0.1");
    }

    @Test
    void missing_header_falls_back_to_the_real_connection_address() {
        assertThat(resolver(1).resolve(exchange(null))).isEqualTo("10.0.0.1");
    }

    @Test
    void header_with_fewer_hops_than_expected_falls_back_to_the_connection_address() {
        assertThat(resolver(2).resolve(exchange("1.2.3.4"))).isEqualTo("10.0.0.1");
    }

    @Test
    void a_value_that_is_not_an_ip_address_is_never_used_as_a_key() {
        assertThat(resolver(1).resolve(exchange("1.2.3.4, <script>alert(1)</script>"))).isEqualTo("10.0.0.1");
    }
}