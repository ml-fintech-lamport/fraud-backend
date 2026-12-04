package ma.antifraud.outbox;

import java.sql.Timestamp;
import java.util.Map;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/** Uses the producer's existing transaction and database; never starts a transaction itself. */
public final class OutboxWriter {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public OutboxWriter(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void write(OutboxEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.hasResource(jdbc.getDataSource())
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalTransactionStateException("Outbox write requires the producer's writable database transaction");
        }
        var envelope = Map.of("event_id", event.eventId().toString(), "type", event.type(),
            "schema_version", event.schemaVersion(), "occurred_at", event.occurredAt().toString(),
            "trace_id", event.traceId(), "payload", event.payload());
        String serialized = json.writeValueAsString(envelope);
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            // JdbcTemplate supplies a close-suppressing proxy; compare its underlying connection.
            if (connection.getAutoCommit() || !DataSourceUtils.isConnectionTransactional(
                    DataSourceUtils.getTargetConnection(connection), jdbc.getDataSource())) {
                throw new IllegalTransactionStateException("Outbox connection must participate in the producer transaction");
            }
            jdbc.update("""
                INSERT INTO outbox_events (event_id, routing_key, payload, created_at) VALUES (?, ?, ?::jsonb, ?)
                """, event.eventId(), event.routingKey(), serialized, Timestamp.from(event.occurredAt()));
            return null;
        });
    }
}
