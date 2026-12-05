package ma.antifraud.risk.ml;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import ma.antifraud.risk.assessment.AssessmentRequest;
import ma.antifraud.risk.domain.DecisionEngine.Prediction;

/** One bounded HTTP attempt when permitted; no attempt while the circuit rejects calls. */
public final class CircuitBreakingMlClient implements MlClient {
    private final MlClient delegate;
    private final CircuitBreaker circuit;
    private final Counter unavailable;
    private final Counter rejected;

    public CircuitBreakingMlClient(MlClient delegate, CircuitBreaker circuit, MeterRegistry metrics) {
        this.delegate = Objects.requireNonNull(delegate);
        this.circuit = Objects.requireNonNull(circuit);
        unavailable = metrics.counter("risk_ml_fallbacks", "cause", "unavailable");
        rejected = metrics.counter("risk_ml_fallbacks", "cause", "circuit_rejected");
        for (var state : CircuitBreaker.State.values()) {
            Gauge.builder("risk_ml_circuit_state", circuit, value -> value.getState() == state ? 1.0 : 0.0)
                .tag("state", state.name().toLowerCase(Locale.ROOT))
                .description("One for the current ML circuit state, zero otherwise").register(metrics);
        }
    }

    @Override
    public Optional<Prediction> predict(AssessmentRequest request, String traceId) {
        // A cancelled caller must not persist a fallback merely because the circuit is open.
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("ML request interrupted");
        try {
            var result = circuit.executeSupplier(() -> Objects.requireNonNull(delegate.predict(request, traceId)));
            if (result.isEmpty()) unavailable.increment();
            return result;
        } catch (CallNotPermittedException ex) {
            rejected.increment();
            return Optional.empty();
        }
    }

    static CircuitBreakerConfig configuration(int windowSize, int minimumCalls, float failureThreshold,
            Duration openWait, int halfOpenCalls, Duration requestTimeout) {
        if (windowSize < 1 || minimumCalls < 1 || minimumCalls > windowSize
                || !Float.isFinite(failureThreshold) || failureThreshold <= 0 || failureThreshold > 100
                || openWait == null || openWait.toMillis() < 1 || halfOpenCalls < 1
                || requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()) {
            throw new IllegalArgumentException("Invalid ML circuit-breaker settings");
        }
        return CircuitBreakerConfig.custom()
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(windowSize).minimumNumberOfCalls(minimumCalls)
            .failureRateThreshold(failureThreshold)
            .waitDurationInOpenState(openWait).permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
            .automaticTransitionFromOpenToHalfOpenEnabled(false)
            .slowCallDurationThreshold(requestTimeout).slowCallRateThreshold(100)
            .recordResult(result -> result instanceof Optional<?> prediction && prediction.isEmpty())
            // HttpMlClient represents transport/timeout/5xx as empty. Exceptions denote
            // invalid contracts, interruption or bugs: propagate and count neither success nor failure.
            .ignoreException(error -> true)
            .build();
    }
}
