package ma.antifraud.consumers;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public record EventEnvelope(UUID id, String type, Instant occurredAt, String traceId, JsonNode payload) {
    public static EventEnvelope read(Message message, JsonMapper json) {
        try {
            JsonNode root = json.readTree(message.getBody());
            var version = root.path("schema_version");
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 1
                    || !root.path("payload").isObject()) throw invalid();
            String type = text(root, "type");
            if (!type.equals(message.getMessageProperties().getReceivedRoutingKey())) throw invalid();
            String rawId = text(root, "event_id");
            var id = UUID.fromString(rawId);
            String trace = text(root, "trace_id");
            if (!rawId.equalsIgnoreCase(id.toString()) || !trace.matches("[A-Za-z0-9_-]{1,64}")) throw invalid();
            return new EventEnvelope(id, type, Instant.parse(text(root, "occurred_at")), trace, root.get("payload"));
        } catch (RuntimeException ex) { throw invalid(); }
    }

    public static AmqpRejectAndDontRequeueException invalid() {
        return new AmqpRejectAndDontRequeueException("Invalid event data");
    }

    public static String text(JsonNode node, String key) {
        var value = node.path(key);
        if (!value.isString() || value.stringValue().isBlank()) throw invalid();
        return value.stringValue();
    }

    public String transactionId() {
        String value = text(payload, "transaction_id");
        if (value.length() > 100 || value.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c))) throw invalid();
        return value;
    }

    public String choice(String key, String... allowed) {
        String value = text(payload, key);
        if (!Set.of(allowed).contains(value)) throw invalid();
        return value;
    }

    public long positive(String key) {
        var n = payload.path(key);
        if (!n.isIntegralNumber() || !n.canConvertToLong() || n.longValue() < 1) throw invalid();
        return n.longValue();
    }
}
