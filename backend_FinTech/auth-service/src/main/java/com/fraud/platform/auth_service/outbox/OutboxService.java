package com.fraud.platform.auth_service.outbox;

import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class OutboxService {

    private final OutboxEventRepository events;
    private final ObjectMapper mapper;
    private final Clock clock;

    public OutboxService(OutboxEventRepository events, ObjectMapper mapper, Clock clock) {
        this.events = events;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** MANDATORY : refuse de s'exécuter hors d'une transaction déjà ouverte. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String routingKey, Map<String, Object> payload) {
        UUID eventId = UUID.randomUUID();
        String traceId = MDC.get("traceId");
        if (traceId == null || traceId.isBlank()) {
            traceId = eventId.toString();
        }

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", eventId.toString());
        envelope.put("type", routingKey);
        envelope.put("schema_version", 1);
        envelope.put("occurred_at", clock.instant().truncatedTo(ChronoUnit.MILLIS).toString());
        envelope.put("trace_id", traceId);
        envelope.put("payload", payload);

        events.save(new OutboxEvent(eventId, routingKey,
                mapper.writeValueAsString(envelope), clock.instant()));
    }
}