package ma.antifraud.risk.ml;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration
class MlConfiguration {
    @Bean(destroyMethod = "close")
    HttpClient mlHttpClient(@Value("${risk.ml.connect-timeout}") Duration connectTimeout) {
        return HttpClient.newBuilder().connectTimeout(connectTimeout)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Bean
    CircuitBreaker mlCircuitBreaker(
            @Value("${risk.ml.circuit-breaker.window-size}") int windowSize,
            @Value("${risk.ml.circuit-breaker.minimum-calls}") int minimumCalls,
            @Value("${risk.ml.circuit-breaker.failure-threshold}") float failureThreshold,
            @Value("${risk.ml.circuit-breaker.open-wait}") Duration openWait,
            @Value("${risk.ml.circuit-breaker.half-open-calls}") int halfOpenCalls,
            @Value("${risk.ml.request-timeout}") Duration requestTimeout) {
        return CircuitBreaker.of("ml-inference", CircuitBreakingMlClient.configuration(
            windowSize, minimumCalls, failureThreshold, openWait, halfOpenCalls, requestTimeout));
    }

    @Bean
    MlClient mlClient(HttpClient mlHttpClient, JsonMapper json,
            @Value("${risk.ml.predict-url}") URI predictUrl,
            @Value("${risk.ml.request-timeout}") Duration requestTimeout,
            CircuitBreaker mlCircuitBreaker, MeterRegistry metrics) {
        return new CircuitBreakingMlClient(new HttpMlClient(mlHttpClient, json, predictUrl, requestTimeout),
            mlCircuitBreaker, metrics);
    }
}
