package ma.antifraud.risk.ml;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import ma.antifraud.risk.assessment.AssessmentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class HttpMlClientTest {
    private static final String VALID = """
        {"transaction_id":"T-1","prediction":0,"probability":0.47,"uncertainty":0.31,
         "model_version":"model-v1","inference_ms":12}
        """;
    private final JsonMapper json = JsonMapper.builder().build();
    private final AssessmentRequest request = new AssessmentRequest("T-1", "C-1", Map.of("amount", 42.0));
    private final AtomicInteger status = new AtomicInteger(200);
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> reply = new AtomicReference<>(VALID);
    private final AtomicReference<String> receivedBody = new AtomicReference<>();
    private final AtomicReference<String> receivedTrace = new AtomicReference<>();
    private HttpServer server;
    private HttpClient transport;
    private java.util.concurrent.ExecutorService executor;
    private URI endpoint;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/predict", exchange -> {
            calls.incrementAndGet();
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            receivedTrace.set(exchange.getRequestHeaders().getFirst("X-Trace-Id"));
            byte[] bytes = reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            try (var body = exchange.getResponseBody()) { body.write(bytes); }
        });
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/predict");
        transport = HttpClient.newHttpClient();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        executor.shutdownNow();
        transport.close();
    }

    @Test
    void validatesSnakeCaseResponseAndRejectsContractErrorsWithoutRetry() {
        var client = new HttpMlClient(transport, json, endpoint, Duration.ofSeconds(2));
        var prediction = client.predict(request, "trace-1").orElseThrow();
        assertEquals(0.47, prediction.probability());
        assertEquals(0.31, prediction.uncertainty());
        assertEquals("model-v1", prediction.modelVersion());
        assertEquals(12, prediction.inferenceMs());
        assertEquals("trace-1", receivedTrace.get());
        assertEquals(json.readTree("{\"transaction_id\":\"T-1\",\"features\":{\"amount\":42.0}}"),
            json.readTree(receivedBody.get()));
        for (String invalid : new String[] {"not-json", "{}", VALID.replace("T-1", "T-2"),
                VALID.replace("0.47", "1.2"), VALID.replace("0.31", "null"),
                VALID.replace("model-v1", " "), VALID.replace("12", "1.5"),
                VALID.replace("12", "-1"), VALID.replace("0.47", "\"0.47\"")}) {
            reply.set(invalid);
            int before = calls.get();
            assertThrows(MlContractException.class, () -> client.predict(request, "trace-1"));
            assertEquals(before + 1, calls.get());
        }
        status.set(422);
        assertThrows(MlContractException.class, () -> client.predict(request, "trace-1"));
    }

    @Test
    void serverFailureAndStalledResponseBodyAreUnavailable() {
        var client = new HttpMlClient(transport, json, endpoint, Duration.ofMillis(300));
        status.set(503);
        assertTrue(client.predict(request, "trace-2").isEmpty());
        assertEquals(1, calls.get());
        server.removeContext("/predict");
        server.createContext("/predict", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 100);
            try {
                Thread.sleep(3000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        long started = System.nanoTime();
        assertTrue(client.predict(request, "trace-2").isEmpty());
        assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(Duration.ofSeconds(2)) < 0);
        assertEquals(2, calls.get());
    }
}
