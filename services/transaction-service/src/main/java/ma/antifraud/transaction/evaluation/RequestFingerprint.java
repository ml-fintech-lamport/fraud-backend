package ma.antifraud.transaction.evaluation;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.databind.json.JsonMapper;

/** Canonical content identity; excludes the idempotency key and transport trace. */
final class RequestFingerprint {
    private final JsonMapper json;

    RequestFingerprint(JsonMapper json) {
        this.json = json;
    }

    String hash(EvaluationRequest request) {
        var features = new TreeMap<String, String>();
        request.features().forEach((name, value) -> features.put(name,
            BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()));
        var content = new TreeMap<String, Object>(Map.of(
            "transactionId", request.transactionId(), "customerId", request.customerId(),
            "amount", request.amount().stripTrailingZeros().toPlainString(),
            "currency", request.currency(), "timestamp", request.timestamp().toString(), "features", features));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(content)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
