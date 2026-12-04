package com.fraud.platform.customer_service.outbox;

import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public OutboxWriter(JdbcClient jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** MANDATORY : appelé hors transaction, cette méthode échoue au lieu d'écrire un événement orphelin. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void write(String type, Map<String, Object> payload) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", id.toString());
        envelope.put("type", type);
        envelope.put("schema_version", 1);
        envelope.put("occurred_at", now.toString());
        envelope.put("trace_id", currentTraceId());
        envelope.put("payload", payload);

        jdbc.sql("""
                INSERT INTO outbox_events (id, event_type, payload, occurred_at)
                VALUES (:id, :type, :payload, :occurredAt)
                """)
                .param("id", id)
                .param("type", type)
                .param("payload", json.writeValueAsString(envelope))
                .param("occurredAt", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
    }

    private static String currentTraceId() {
        String traceId = MDC.get("traceId");   // à vérifier : voir la note ci-dessous
        return (traceId != null && !traceId.isBlank()) ? traceId : UUID.randomUUID().toString();
    }
}