package ma.antifraud.outbox;

import java.util.UUID;

/** The relay forwards stored JSON unchanged; no model features or Java class headers are added. */
public record PendingEvent(long id, UUID eventId, String routingKey, String envelopeJson) {}
