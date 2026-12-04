package ma.antifraud.outbox;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Envelope metadata is explicit: this library does not decide the business event type. */
public record OutboxEvent(UUID eventId, String routingKey, String type, int schemaVersion,
        Instant occurredAt, String traceId, Map<String, ?> payload) {
    public OutboxEvent {
        Objects.requireNonNull(eventId);
        Objects.requireNonNull(occurredAt);
        if (routingKey == null || !routingKey.matches("[A-Za-z0-9_.-]{1,100}")) {
            throw new IllegalArgumentException("Invalid event routing key");
        }
        if (type == null || type.isBlank() || schemaVersion < 1) {
            throw new IllegalArgumentException("Event type and positive schema version required");
        }
        if (traceId == null || !traceId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Valid trace ID required");
        }
        payload = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(payload)));
    }
}
