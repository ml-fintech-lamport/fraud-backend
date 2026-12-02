package ma.antifraud.risk.ml;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import ma.antifraud.risk.assessment.AssessmentRequest;
import ma.antifraud.risk.domain.DecisionEngine.Prediction;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One bounded call, including response-body consumption. No application-level retry. */
public final class HttpMlClient implements MlClient {
    private final HttpClient http;
    private final JsonMapper json;
    private final URI predictUrl;
    private final Duration timeout;

    public HttpMlClient(HttpClient http, JsonMapper json, URI predictUrl, Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) throw new IllegalArgumentException("Positive ML timeout required");
        if (!"http".equals(predictUrl.getScheme()) && !"https".equals(predictUrl.getScheme())) {
            throw new IllegalArgumentException("ML URL must use HTTP or HTTPS");
        }
        this.http = http;
        this.json = json;
        this.predictUrl = predictUrl;
        this.timeout = timeout;
    }

    @Override
    public Optional<Prediction> predict(AssessmentRequest request, String traceId) {
        var body = json.writeValueAsString(Map.of("transaction_id", request.transactionId(), "features", request.features()));
        var message = HttpRequest.newBuilder(predictUrl).timeout(timeout)
            .header("Content-Type", "application/json").header("Accept", "application/json")
            .header("X-Trace-Id", traceId).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var pending = http.sendAsync(message, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try {
            response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            pending.cancel(true);
            return Optional.empty();
        } catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("ML request interrupted");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException) return Optional.empty();
            throw new IllegalStateException("ML transport failed");
        }
        if (response.statusCode() >= 500 && response.statusCode() <= 599) return Optional.empty();
        if (response.statusCode() != 200) {
            throw new MlContractException("ML returned unexpected HTTP status " + response.statusCode());
        }
        return Optional.of(parse(response.body(), request.transactionId()));
    }

    private Prediction parse(String body, String transactionId) {
        try {
            JsonNode root = json.readTree(body);
            if (root == null || !root.isObject()
                    || !root.path("transaction_id").isString()
                    || !transactionId.equals(root.path("transaction_id").asString())
                    || !root.path("prediction").isIntegralNumber()
                    || !(root.path("prediction").asInt() == 0 || root.path("prediction").asInt() == 1)
                    || !root.path("prediction").canConvertToInt()
                    || !root.path("probability").isNumber() || !root.path("uncertainty").isNumber()
                    || !root.path("model_version").isString()
                    || root.path("model_version").asString().length() > 200
                    || !root.path("inference_ms").isIntegralNumber()
                    || !root.path("inference_ms").canConvertToLong()) {
                throw new MlContractException("Invalid ML response schema");
            }
            return new Prediction(root.path("probability").asDouble(), root.path("uncertainty").asDouble(),
                root.path("model_version").asString(), root.path("inference_ms").asLong());
        } catch (JacksonException | IllegalArgumentException ex) {
            throw new MlContractException("Invalid ML response values");
        }
    }
}
