package com.fraud.platform.auth_service.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long seq;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(name = "routing_key", nullable = false)
    private String routingKey;

    @Column(nullable = false)
    private String body;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(nullable = false)
    private int attempts;

    protected OutboxEvent() {
    }

    public OutboxEvent(UUID eventId, String routingKey, String body, Instant createdAt) {
        this.eventId = eventId;
        this.routingKey = routingKey;
        this.body = body;
        this.createdAt = createdAt;
    }

    public void markPublished(Instant at) {
        this.publishedAt = at;
    }

    public void recordFailure() {
        this.attempts++;
    }

    public boolean isPublished() { return publishedAt != null; }
    public Long getSeq() { return seq; }
    public UUID getEventId() { return eventId; }
    public String getRoutingKey() { return routingKey; }
    public String getBody() { return body; }
    public int getAttempts() { return attempts; }
}