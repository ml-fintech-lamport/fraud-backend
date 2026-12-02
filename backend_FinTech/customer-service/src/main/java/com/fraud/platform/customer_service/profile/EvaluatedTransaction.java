package com.fraud.platform.customer_service.profile;

import java.time.Instant;
import java.util.UUID;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

record EvaluatedTransaction(UUID eventId, String transactionId, String customerId, Decision decision, String traceId) {
    enum Decision { APPROVE, REVIEW, BLOCK }

    static EvaluatedTransaction read(byte[] body, JsonMapper json) {
        try {
            JsonNode root = json.readTree(body);
            var version = root.path("schema_version");
            if (!"transaction.evaluated".equals(text(root, "type")) || !version.isIntegralNumber()
                    || !version.canConvertToInt() || version.intValue() != 1) throw new IllegalArgumentException();
            String id = text(root, "event_id");
            UUID eventId = UUID.fromString(id);
            String trace = text(root, "trace_id");
            Instant.parse(text(root, "occurred_at"));
            JsonNode payload = root.path("payload");
            String customer = text(payload, "customer_id");
            String tx = text(payload, "transaction_id");
            if (!eventId.toString().equalsIgnoreCase(id) || !trace.matches("[A-Za-z0-9_-]{1,64}")
                    || !customer.matches("C-[0-9]{1,10}") || tx.isBlank() || tx.length() > 100
                    || tx.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c))) {
                throw new IllegalArgumentException();
            }
            return new EvaluatedTransaction(eventId, tx, customer, Decision.valueOf(text(payload, "decision")), trace);
        } catch (RuntimeException ex) {
            throw new AmqpRejectAndDontRequeueException("Invalid transaction.evaluated v1 event");
        }
    }

    private static String text(JsonNode node, String key) {
        var value = node.path(key);
        if (!value.isString()) throw new IllegalArgumentException();
        return value.stringValue();
    }
}
