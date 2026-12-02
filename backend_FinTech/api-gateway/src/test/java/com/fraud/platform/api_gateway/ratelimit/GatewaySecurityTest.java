package com.fraud.platform.api_gateway;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.fraud.platform.api_gateway.TestKeys.AUDIENCE;
import static com.fraud.platform.api_gateway.TestKeys.ISSUER;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewaySecurityTest {

    static final TestKeys keys = new TestKeys();
    static final FakeBackend backend = new FakeBackend();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("auth.jwt.public-keys-dir", () -> keys.directory().toString());
        registry.add("AUTH_URL", backend::url);
        registry.add("CUSTOMER_URL", backend::url);
        registry.add("TRANSACTION_URL", backend::url);
        registry.add("RISK_URL", () -> "http://127.0.0.1:1");          // personne n'écoute : service arrêté
        registry.add("spring.cloud.gateway.server.webflux.httpclient.response-timeout", () -> "1s");
        registry.add("management.server.port", () -> "-1");
        registry.add("RATE_LIMIT_PER_MINUTE", () -> "5");
        registry.add("RATE_LIMIT_SYSTEM_PER_MINUTE", () -> "50");
        registry.add("LOGIN_RATE_LIMIT_PER_MINUTE", () -> "3");
        registry.add("MAX_REQUEST_BYTES", () -> "1KB");
    }

    @Value("${local.server.port}")
    int port;

    WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        backend.reset();
    }

    private static String bearer(String role) {
        return "Bearer " + keys.token(UUID.randomUUID().toString(), role);   // un utilisateur neuf à chaque appel
    }

    // ---------- authentification ----------

    @Test
    void request_without_token_gets_401_in_the_common_format_with_a_trace_id() {
        client.get().uri("/api/v1/customers/C-1").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().exists("X-Trace-Id")
                .expectBody()
                .jsonPath("$.error").isEqualTo("UNAUTHORIZED")
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.traceId").isNotEmpty();
        assertThat(backend.requestCount()).isZero();
    }

    static Stream<Arguments> forgedTokens() {
        Instant later = Instant.now().plusSeconds(600);
        return Stream.of(
                Arguments.of("expiré depuis 5 minutes",
                        keys.sign(keys.trusted(), "k1", ISSUER, AUDIENCE, "1", "ADMIN", Instant.now().minusSeconds(300))),
                Arguments.of("mauvais émetteur",
                        keys.sign(keys.trusted(), "k1", "evil-issuer", AUDIENCE, "1", "ADMIN", later)),
                Arguments.of("mauvaise audience",
                        keys.sign(keys.trusted(), "k1", ISSUER, "autre-appli", "1", "ADMIN", later)),
                Arguments.of("kid inconnu",
                        keys.sign(keys.trusted(), "k99", ISSUER, AUDIENCE, "1", "ADMIN", later)),
                Arguments.of("sans kid",
                        keys.sign(keys.trusted(), null, ISSUER, AUDIENCE, "1", "ADMIN", later)),
                Arguments.of("signé avec la clé d'un attaquant",
                        keys.sign(keys.attacker(), "k1", ISSUER, AUDIENCE, "1", "ADMIN", later)),
                Arguments.of("alg none (aucune signature)", keys.unsigned("1", "ADMIN")),
                Arguments.of("texte quelconque", "pas.un.jeton"));
    }

    @ParameterizedTest(name = "jeton {0} -> 401, rien n'atteint le service")
    @MethodSource("forgedTokens")
    void forged_tokens_are_rejected_and_never_reach_the_service(String label, String token) {
        client.get().uri("/api/v1/customers/C-1")
                .header("Authorization", "Bearer " + token)
                .exchange()
                .expectStatus().isUnauthorized();
        assertThat(backend.requestCount()).isZero();
    }

    // ---------- routage et en-têtes ----------

    @Test
    void valid_token_is_routed_and_forwarded_unchanged() {
        String authorization = bearer("ANALYST");
        client.get().uri("/api/v1/customers/C-1")
                .header("Authorization", authorization)
                .exchange()
                .expectStatus().isOk();
        assertThat(backend.lastRequest()).containsEntry("authorization", authorization);
    }

    @Test
    void identity_headers_sent_by_the_client_never_reach_the_service() {
        client.get().uri("/api/v1/customers/C-1")
                .header("Authorization", bearer("ANALYST"))
                .header("X-User-Role", "ADMIN")
                .header("X-User-Id", "1")
                .exchange()
                .expectStatus().isOk();
        Map<String, String> seen = backend.lastRequest();
        assertThat(seen).doesNotContainKeys("x-user-role", "x-user-id");
    }

    @Test
    void invalid_trace_id_is_replaced_and_a_valid_one_is_kept() {
        client.get().uri("/api/v1/customers/C-1")
                .header("Authorization", bearer("ANALYST"))
                .header("X-Trace-Id", "invalid.trace")
                .exchange()
                .expectHeader().value("X-Trace-Id", value -> assertThat(value).isNotEqualTo("invalid.trace"));
        assertThat(backend.lastRequest().get("x-trace-id")).isNotEqualTo("invalid.trace");

        client.get().uri("/api/v1/customers/C-1")
                .header("Authorization", bearer("ANALYST"))
                .header("X-Trace-Id", "0123456789abcdef")
                .exchange()
                .expectHeader().valueEquals("X-Trace-Id", "0123456789abcdef");
    }

    // ---------- droits et chemins ----------

    @Test
    void excluded_routes_are_not_exposed() {
        client.get().uri("/api/v1/audit").header("Authorization", bearer("ANALYST"))
                .exchange().expectStatus().isForbidden()
                .expectBody().jsonPath("$.error").isEqualTo("FORBIDDEN");
    }

    @Test
    void unknown_paths_are_denied_even_with_a_valid_admin_token() {
        client.get().uri("/inconnu").header("Authorization", bearer("ADMIN"))
                .exchange().expectStatus().isForbidden();
        assertThat(backend.requestCount()).isZero();
    }

    @Test
    void internal_routes_are_never_reachable_through_the_gateway() {
        client.post().uri("/internal/auth/service-token").header("Authorization", bearer("ADMIN"))
                .exchange().expectStatus().isForbidden();
        assertThat(backend.requestCount()).isZero();
    }

    // ---------- pannes et limites ----------

    @Test
    void stopped_service_gives_503_in_the_common_format() {
        client.get().uri("/api/v1/decision-rules").header("Authorization", bearer("ADMIN"))
                .exchange().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.error").isEqualTo("UPSTREAM_UNAVAILABLE");
    }

    @Test
    void slow_service_gives_504() {
        client.get().uri("/api/v1/customers/slow").header("Authorization", bearer("ADMIN"))
                .exchange().expectStatus().isEqualTo(504)
                .expectBody().jsonPath("$.error").isEqualTo("UPSTREAM_TIMEOUT");
    }

    @Test
    void oversized_body_is_refused_with_413() {
        client.post().uri("/api/v1/customers")
                .header("Authorization", bearer("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("x".repeat(2048))
                .exchange().expectStatus().isEqualTo(413);
        assertThat(backend.requestCount()).isZero();
    }

    // ---------- limitation de débit ----------

    @Test
    void per_user_quota_returns_429_with_retry_after_without_affecting_other_users() {
        String subject = "quota-" + UUID.randomUUID();
        String token = "Bearer " + keys.token(subject, "ANALYST");
        for (int i = 0; i < 5; i++) {
            client.get().uri("/api/v1/customers/C-1").header("Authorization", token)
                    .exchange().expectStatus().isOk();
        }
        client.get().uri("/api/v1/customers/C-1").header("Authorization", token)
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().exists("Retry-After")
                .expectBody().jsonPath("$.error").isEqualTo("RATE_LIMITED");

        client.get().uri("/api/v1/customers/C-1").header("Authorization", bearer("ANALYST"))
                .exchange().expectStatus().isOk();
    }

    @Test
    void system_role_has_a_higher_quota() {
        String token = "Bearer " + keys.token("system-" + UUID.randomUUID(), "SYSTEM");
        for (int i = 0; i < 10; i++) {   // plus que le quota normal (5)
            client.get().uri("/api/v1/transactions/tx-1").header("Authorization", token)
                    .exchange().expectStatus().isOk();
        }
    }

    @Test
    void login_quota_per_ip_also_counts_an_encoded_variant_of_the_path() {
        String body = "{\"email\":\"x@bank.internal\",\"password\":\"mauvais\"}";
        for (int i = 0; i < 3; i++) {
            client.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body).exchange().expectStatus().isOk();
        }
        // 4e essai : le même chemin, mais avec "l" écrit %6c. Il doit être compté et refusé.
        client.post().uri(URI.create("http://localhost:" + port + "/api/v1/auth/%6cogin"))
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().exists("Retry-After");
    }
}