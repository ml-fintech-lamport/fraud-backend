package com.fraud.platform.auth_service.outbox;

import com.fraud.platform.auth_service.TestSigningKeys;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ma.antifraud.outbox.OutboxPublishException;
import ma.antifraud.outbox.OutboxRelay;
import ma.antifraud.outbox.PendingEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(properties = "outbox.relay.enabled=false")
class OutboxRelayTest extends TestSigningKeys {
    @Container @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void failedConfirmPreservesLegacyRowsAndConfirmedRetryKeepsEventIds() {
        db.update("UPDATE outbox_events SET published_at = now() WHERE published_at IS NULL");
        List<UUID> ids = List.of(UUID.randomUUID(), UUID.randomUUID());
        for (var id : ids) {
            db.update("INSERT INTO outbox_events(event_id, routing_key, body, created_at) VALUES (?, 'user.created', '{}', now())", id);
        }
        var attempts = new ArrayList<PendingEvent>();
        OutboxRelay relay = OutboxRelay.forProducerView(db, transactions, event -> {
            attempts.add(event);
            if (attempts.size() == 1) throw new OutboxPublishException("Test unavailable");
        }, new SimpleMeterRegistry(), 50);
        assertThat(relay.relayBatch()).isZero();
        assertThat(db.queryForObject("SELECT attempts FROM outbox_events WHERE event_id = ? AND published_at IS NULL",
                Integer.class, ids.getFirst())).isOne();
        assertThat(relay.relayBatch()).isEqualTo(2);
        assertThat(attempts).extracting(PendingEvent::eventId).containsExactly(ids.getFirst(), ids.getFirst(), ids.getLast());
        assertThat(relay.relayBatch()).isZero();
    }
}
