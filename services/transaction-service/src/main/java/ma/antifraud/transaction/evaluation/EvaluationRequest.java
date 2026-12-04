package ma.antifraud.transaction.evaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;

/** Application input only; public DTO/error contracts still need agreement. */
public record EvaluationRequest(String transactionId, String customerId, BigDecimal amount,
        String currency, Instant timestamp, Map<String, Double> features) {
    public EvaluationRequest {
        identifier(transactionId, 100, "transactionId");
        identifier(customerId, 30, "customerId");
        if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("Amount must be positive");
        try {
            amount = amount.setScale(4, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Amount supports at most four decimal places");
        }
        if (amount.precision() > 19) throw new IllegalArgumentException("Amount exceeds database precision");
        if (currency == null || !currency.matches("[A-Z]{3}")) throw new IllegalArgumentException("Invalid currency");
        if (timestamp == null) throw new IllegalArgumentException("Timestamp is required");
        if (features == null || features.isEmpty()) throw new IllegalArgumentException("Features are required");
        features.forEach((name, value) -> {
            if (name == null || name.isBlank() || value == null || !Double.isFinite(value)) {
                throw new IllegalArgumentException("Features must have names and finite numeric values");
            }
        });
        features = Map.copyOf(features);
    }

    static void identifier(String value, int limit, String name) {
        if (value == null || value.isBlank() || value.length() > limit
                || value.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException("Invalid " + name);
        }
    }
}
