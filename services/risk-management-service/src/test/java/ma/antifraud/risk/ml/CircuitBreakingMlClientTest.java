package ma.antifraud.risk.ml;

import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ma.antifraud.risk.assessment.AssessmentRequest;
import ma.antifraud.risk.domain.DecisionEngine.Prediction;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static io.github.resilience4j.circuitbreaker.CircuitBreaker.State.*;
import static org.junit.jupiter.api.Assertions.*;

class CircuitBreakingMlClientTest {
    private final AssessmentRequest request = new AssessmentRequest("T-1", "C-1", Map.of("amount", 42.0));
    private final MutableClock clock = new MutableClock();
    private static final String VALID = """
        {"transaction_id":"T-1","prediction":0,"probability":0.1,"uncertainty":0.1,
         "model_version":"test-v1","inference_ms":1}
        """;

    @Test
    void httpFailuresOpenCircuitAndClockDrivenProbesRecoverWithoutHidingContractErrors() throws Exception {
        var status = new AtomicInteger(503);
        var body = new AtomicReference<>(VALID);
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/predict", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        var metrics = new SimpleMeterRegistry();
        try (var http = HttpClient.newHttpClient()) {
            var circuit = circuit();
            var transport = new HttpMlClient(http, JsonMapper.builder().build(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/predict"), Duration.ofSeconds(2));
            var client = new CircuitBreakingMlClient(transport, circuit, metrics);
            assertTrue(client.predict(request, "trace").isEmpty());
            assertEquals(CLOSED, circuit.getState());
            assertTrue(client.predict(request, "trace").isEmpty());
            assertEquals(OPEN, circuit.getState());
            assertEquals(2, calls.get()); // One HTTP attempt each, no hidden retries.
            assertTrue(client.predict(request, "trace").isEmpty());
            assertEquals(2, calls.get());
            assertEquals(1.0, metrics.get("risk_ml_circuit_state").tag("state", "open").gauge().value());
            assertEquals(2.0, metrics.get("risk_ml_fallbacks").tag("cause", "unavailable").counter().count());
            assertEquals(1.0, metrics.get("risk_ml_fallbacks").tag("cause", "circuit_rejected").counter().count());

            // The first probe still fails: half-open returns to open, and calls are rejected again.
            clock.advance(Duration.ofSeconds(31));
            assertTrue(client.predict(request, "trace").isEmpty());
            assertEquals(3, calls.get());
            assertEquals(OPEN, circuit.getState());
            assertTrue(client.predict(request, "trace").isEmpty());
            assertEquals(3, calls.get());

            // A contract error on a probe is propagated and releases the half-open permit.
            clock.advance(Duration.ofSeconds(31));
            status.set(200);
            body.set("{}");
            assertThrows(MlContractException.class, () -> client.predict(request, "trace"));
            assertEquals(HALF_OPEN, circuit.getState());
            assertEquals(0, circuit.getMetrics().getNumberOfBufferedCalls());
            body.set(VALID);
            assertTrue(client.predict(request, "trace").isPresent());
            assertEquals(CLOSED, circuit.getState());
            assertEquals(1.0, metrics.get("risk_ml_circuit_state").tag("state", "closed").gauge().value());

            status.set(422);
            for (int i = 0; i < 3; i++) assertThrows(MlContractException.class, () -> client.predict(request, "trace"));
            assertEquals(CLOSED, circuit.getState());
            assertEquals(0, circuit.getMetrics().getNumberOfBufferedCalls());
            status.set(200);
            assertTrue(client.predict(request, "trace").isPresent());
        } finally { server.stop(0); metrics.close(); }
    }

    @Test
    void halfOpenAllowsOnlyConfiguredProbesAndInterruptedCallDoesNotBecomeFallback() throws Exception {
        var circuit = circuit();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var metrics = new SimpleMeterRegistry();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var client = new CircuitBreakingMlClient((input, trace) -> {
                calls.incrementAndGet();
                entered.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new AssertionError(ex); }
                return Optional.of(new Prediction(0.1, 0.1, "test-v1", 1));
            }, circuit, metrics);
            circuit.transitionToOpenState();
            clock.advance(Duration.ofSeconds(31));
            var probe = workers.submit(() -> client.predict(request, "probe"));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(HALF_OPEN, circuit.getState());
                assertTrue(client.predict(request, "excess").isEmpty());
                assertEquals(1, calls.get());
            } finally { release.countDown(); }
            assertTrue(probe.get(5, TimeUnit.SECONDS).isPresent());
            assertEquals(CLOSED, circuit.getState());

            circuit.transitionToOpenState();
            double rejected = metrics.get("risk_ml_fallbacks").tag("cause", "circuit_rejected").counter().count();
            Thread.currentThread().interrupt();
            try {
                assertThrows(IllegalStateException.class, () -> client.predict(request, "cancelled"));
                assertTrue(Thread.currentThread().isInterrupted());
            } finally { Thread.interrupted(); }
            assertEquals(rejected, metrics.get("risk_ml_fallbacks").tag("cause", "circuit_rejected").counter().count());
            assertEquals(1, calls.get());
        } finally { metrics.close(); }
        assertThrows(IllegalArgumentException.class, () -> CircuitBreakingMlClient.configuration(
            2, 3, 50, Duration.ofSeconds(30), 1, Duration.ofSeconds(2)));
    }

    private CircuitBreaker circuit() {
        var config = CircuitBreakingMlClient.configuration(2, 2, 50, Duration.ofSeconds(30), 1, Duration.ofSeconds(2));
        return CircuitBreaker.of("test-ml", CircuitBreakerConfig.from(config).clock(clock).build());
    }

    /** Advance the cooldown deterministically without sleeping or forcing recovery transitions. */
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;
        private final ZoneId zone;
        MutableClock() { this(new AtomicReference<>(Instant.parse("2026-11-07T00:00:00Z")), ZoneOffset.UTC); }
        private MutableClock(AtomicReference<Instant> now, ZoneId zone) { this.now = now; this.zone = zone; }
        void advance(Duration duration) { now.updateAndGet(value -> value.plus(duration)); }
        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new MutableClock(now, zone); }
        @Override public Instant instant() { return now.get(); }
    }
}
