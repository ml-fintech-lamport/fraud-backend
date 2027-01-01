package ma.antifraud.transaction.client;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import ma.antifraud.transaction.evaluation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import static ma.antifraud.transaction.evaluation.EvaluationException.Code.*;

/** Auth's SERVICE credential is used internally; caller SYSTEM tokens are never forwarded. */
@Component
public class BackendClients implements CustomerLookup, RiskAssessor {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BackendClients.class);
    private final HttpClient http;
    private final JsonMapper json;
    private final URI tokenUrl;
    private final String customerUrl;
    private final URI riskUrl;
    private final String clientId;
    private final String clientSecret;
    private final Duration timeout;
    private final Duration riskTimeout;
    private final Duration authTimeout;
    private final ReentrantLock tokenLock = new ReentrantLock();
    private record Token(String value, Instant renewAt) {}
    private volatile Token cached;

    public BackendClients(JsonMapper json,
            @Value("${transaction.auth-token-url}") URI tokenUrl,
            @Value("${transaction.customer-url}") String customerUrl,
            @Value("${transaction.risk-url}") URI riskUrl,
            @Value("${transaction.client-id}") String clientId,
            @Value("${transaction.client-secret:}") String clientSecret,
            @Value("${transaction.http-timeout}") Duration timeout,
            @Value("${transaction.risk-timeout}") Duration riskTimeout,
            @Value("${transaction.auth-timeout}") Duration authTimeout) {
        if (timeout.isNegative() || timeout.isZero() || riskTimeout.isNegative() || riskTimeout.isZero()
                || authTimeout.isNegative() || authTimeout.isZero()) {
            throw new IllegalArgumentException("Positive HTTP timeouts required");
        }
        for (URI uri : new URI[] {tokenUrl, URI.create(customerUrl), riskUrl}) {
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("Invalid backend URL");
            }
        }
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
        this.json = json; this.tokenUrl = tokenUrl; this.customerUrl = customerUrl.replaceAll("/+$", "");
        this.riskUrl = riskUrl; this.clientId = clientId; this.clientSecret = clientSecret;
        this.timeout = timeout; this.riskTimeout = riskTimeout; this.authTimeout = authTimeout;
    }

    void warmRiskConnection() {
        var budget = Duration.ofSeconds(1);
        var probe = request(riskUrl.resolve("/actuator/health/readiness"), UUID.randomUUID().toString(), budget);
        try {
            send(probe.GET().build(), budget);
        } catch (IllegalStateException ex) {
            LOG.debug("Risk connection warm-up deferred until first use");
        }
    }

    @Override
    public Result lookup(String customerId, String traceId) {
        try {
            String token = token(traceId);
            URI uri = URI.create(customerUrl + "/" + URLEncoder.encode(customerId, StandardCharsets.UTF_8));
            var response = send(request(uri, traceId, timeout).header("Authorization", "Bearer " + token).GET().build(), timeout);
            if (response.statusCode() == 401) invalidate(token);
            if (response.statusCode() == 404) return Result.NOT_FOUND;
            if (response.statusCode() != 200) {
                LOG.warn("Customer lookup returned HTTP {}", response.statusCode());
                return Result.UNAVAILABLE;
            }
            var body = json.readTree(response.body());
            return body != null && body.path("customerId").isString()
                && customerId.equals(body.path("customerId").asString()) ? Result.FOUND : Result.UNAVAILABLE;
        } catch (RuntimeException ex) {
            LOG.warn("Customer lookup unavailable ({})", ex.getClass().getSimpleName());
            return Result.UNAVAILABLE;
        }
    }

    @Override
    public DecisionResponse assess(EvaluationRequest request, String traceId) {
        HttpResponse<String> response;
        try {
            String token = token(traceId);
            String body = json.writeValueAsString(Map.of("transactionId", request.transactionId(),
                "customerId", request.customerId(), "features", request.features()));
            response = send(request(riskUrl, traceId, riskTimeout).header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), riskTimeout);
            if (response.statusCode() == 401) invalidate(token);
        } catch (RuntimeException ex) { throw new EvaluationException(RISK_UNAVAILABLE); }
        if (response.statusCode() >= 500 || response.statusCode() == 401 || response.statusCode() == 403) {
            throw new EvaluationException(RISK_UNAVAILABLE);
        }
        if (response.statusCode() != 200) throw new EvaluationException(INVALID_RISK_RESPONSE);
        try {
            var result = json.readValue(response.body(), DecisionResponse.class);
            if (result == null || !request.transactionId().equals(result.transactionId())) throw new IllegalArgumentException();
            return result;
        } catch (RuntimeException ex) { throw new EvaluationException(INVALID_RISK_RESPONSE); }
    }

    private String token(String traceId) {
        var current = cached;
        if (current != null && Instant.now().isBefore(current.renewAt())) return current.value();
        boolean locked = false;
        try {
            locked = tokenLock.tryLock(authTimeout.toNanos(), TimeUnit.NANOSECONDS);
            if (!locked) throw new IllegalStateException("Service authentication busy");
            current = cached;
            if (current != null && Instant.now().isBefore(current.renewAt())) return current.value();
            if (clientSecret.isBlank()) throw new IllegalStateException("Service credentials not configured");
            Instant started = Instant.now();
            var response = send(request(tokenUrl, traceId, authTimeout).POST(HttpRequest.BodyPublishers.ofString(
                json.writeValueAsString(Map.of("clientId", clientId, "clientSecret", clientSecret)))).build(), authTimeout);
            if (response.statusCode() != 200) {
                LOG.warn("Service authentication returned HTTP {}", response.statusCode());
                throw new IllegalStateException("Service authentication unavailable");
            }
            var body = json.readTree(response.body());
            if (body == null || !body.path("accessToken").isString() || body.path("accessToken").asString().isBlank()
                    || !"Bearer".equals(body.path("tokenType").asString()) || !body.path("expiresIn").isIntegralNumber()
                    || !body.path("expiresIn").canConvertToLong()) throw new IllegalStateException("Invalid service token response");
            long seconds = body.path("expiresIn").asLong();
            if (seconds < 1 || seconds > 3600) throw new IllegalStateException("Invalid service token lifetime");
            cached = new Token(body.path("accessToken").asString(), started.plusSeconds(seconds - Math.min(30, seconds / 2)));
            return cached.value();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Service authentication interrupted");
        } finally { if (locked) tokenLock.unlock(); }
    }

    private void invalidate(String used) {
        // Do not evict a token another request has just refreshed.
        if (tokenLock.tryLock()) {
            try { if (cached != null && cached.value().equals(used)) cached = null; }
            finally { tokenLock.unlock(); }
        }
    }
    private HttpRequest.Builder request(URI uri, String traceId, Duration budget) {
        return HttpRequest.newBuilder(uri).timeout(budget).header("Content-Type", "application/json")
            .header("Accept", "application/json").header("X-Trace-Id", traceId);
    }
    private HttpResponse<String> send(HttpRequest request, Duration budget) {
        var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try { return pending.get(budget.toNanos(), TimeUnit.NANOSECONDS); }
        catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Backend request interrupted");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
            pending.cancel(true);
            LOG.warn("Backend request to {} failed ({})", request.uri().getHost(), ex.getClass().getSimpleName());
            throw new IllegalStateException("Backend unavailable");
        }
    }
}
