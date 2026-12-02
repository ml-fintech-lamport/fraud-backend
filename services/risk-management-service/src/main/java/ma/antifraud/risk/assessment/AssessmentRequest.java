package ma.antifraud.risk.assessment;

import java.util.Map;

/** Internal application input; the shared HTTP DTO contract remains pending. */
public record AssessmentRequest(String transactionId, String customerId, Map<String, Double> features) {
    public AssessmentRequest {
        identifier(transactionId, 100, "transactionId");
        identifier(customerId, 30, "customerId");
        if (features == null || features.isEmpty()) {
            throw new IllegalArgumentException("Features are required");
        }
        features.forEach((name, value) -> {
            if (name == null || name.isBlank() || value == null || !Double.isFinite(value)) {
                throw new IllegalArgumentException("Features must have names and finite numeric values");
            }
        });
        features = Map.copyOf(features);
    }

    private static void identifier(String value, int limit, String name) {
        if (value == null || value.isBlank() || value.length() > limit
                || value.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException("Invalid " + name);
        }
    }
}
