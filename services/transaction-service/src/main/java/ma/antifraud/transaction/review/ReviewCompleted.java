package ma.antifraud.transaction.review;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Local consumer of risk's provisional snake_case v1 contract; ignores unrelated fields. */
public record ReviewCompleted(UUID eventId, String transactionId, long caseId, String finalDecision,
        Instant occurredAt, String traceId) {
    public ReviewCompleted {
        if (eventId == null || occurredAt == null || caseId < 1 || transactionId == null
                || occurredAt.isBefore(Instant.parse("0001-01-01T00:00:00Z"))
                || !occurredAt.isBefore(Instant.parse("+10000-01-01T00:00:00Z"))
                || transactionId.isBlank() || transactionId.length() > 100
                || transactionId.codePoints().anyMatch(Character::isISOControl)
                || !("APPROVED".equals(finalDecision) || "REJECTED".equals(finalDecision))
                || traceId == null || !traceId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new InvalidReviewEventException("Invalid review fields");
        }
    }

    public static ReviewCompleted decode(byte[] body, JsonMapper json) {
        if (body.length == 0 || body.length > 65536) throw new InvalidReviewEventException("Invalid event size");
        try {
            JsonNode root = json.readTree(body);
            if (!root.isObject() || !"review.completed".equals(string(root, "type"))
                    || !root.path("schema_version").isIntegralNumber()
                    || !root.path("schema_version").canConvertToInt()
                    || root.path("schema_version").intValue() != 1) {
                throw new InvalidReviewEventException("Unsupported review contract");
            }
            var payload = root.path("payload");
            var caseId = payload.path("case_id");
            if (!caseId.isIntegralNumber() || !caseId.canConvertToLong()) {
                throw new InvalidReviewEventException("Invalid case ID");
            }
            String eventId = string(root, "event_id");
            UUID id = UUID.fromString(eventId);
            if (!id.toString().equalsIgnoreCase(eventId)) throw new InvalidReviewEventException("Invalid event ID");
            return new ReviewCompleted(id, string(payload, "transaction_id"), caseId.longValue(),
                string(payload, "final_decision"), Instant.parse(string(root, "occurred_at")), string(root, "trace_id"));
        } catch (InvalidReviewEventException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new InvalidReviewEventException("Malformed review event");
        }
    }

    private static String string(JsonNode node, String name) {
        if (!node.path(name).isString()) throw new InvalidReviewEventException("Missing or invalid review field");
        return node.path(name).stringValue();
    }

    public String fingerprint() {
        // Length prefix keeps arbitrary transaction IDs unambiguous. Trace/unknown fields are not business identity.
        String value = transactionId.length() + ":" + transactionId + ":" + caseId + ":" + finalDecision + ":" + occurredAt;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
