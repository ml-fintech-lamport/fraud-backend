package ma.antifraud.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** At-least-once delivery: a crash after publish but before commit can repeat an event. */
public final class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final JdbcTemplate jdbc;
    private final ConfirmedPublisher publisher;
    private final TransactionTemplate transaction;
    private final int batchSize;
    private final Counter failures;
    private final String pendingQuery;
    private final Object[] pendingArguments;
    private final String table;
    private final boolean recordAttempts;

    public OutboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions, ConfirmedPublisher publisher,
            MeterRegistry metrics, int batchSize, int transactionTimeoutSeconds) {
        this(jdbc, transactions, publisher, metrics, batchSize, transactionTimeoutSeconds, List.of());
    }

    /** Exact routing keys; an empty list retains the unrestricted relay behavior. */
    public OutboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions, ConfirmedPublisher publisher,
            MeterRegistry metrics, int batchSize, int transactionTimeoutSeconds, List<String> routingKeys) {
        this(jdbc, transactions, publisher, metrics, batchSize, transactionTimeoutSeconds, routingKeys, false);
    }

    /** The updatable view retains the producer's original event IDs, envelope and retry metadata. */
    public static OutboxRelay forProducerView(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            ConfirmedPublisher publisher, MeterRegistry metrics, int batchSize) {
        return new OutboxRelay(jdbc, transactions, publisher, metrics, batchSize, 30, List.of(), true);
    }

    private OutboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions, ConfirmedPublisher publisher,
            MeterRegistry metrics, int batchSize, int transactionTimeoutSeconds, List<String> routingKeys,
            boolean producerView) {
        if (batchSize < 1 || batchSize > 1000 || transactionTimeoutSeconds < 1) {
            throw new IllegalArgumentException("Batch size must be 1..1000 and transaction timeout positive");
        }
        var keys = List.copyOf(routingKeys);
        if (keys.stream().anyMatch(key -> key.isBlank() || !key.equals(key.strip())
                || key.contains("*") || key.contains("#"))) {
            throw new IllegalArgumentException("Routing keys must be nonblank exact values, without wildcards");
        }
        table = producerView ? "outbox_relay_events" : "outbox_events";
        recordAttempts = producerView;
        pendingQuery = "SELECT id, event_id, routing_key, payload::text AS envelope_json FROM " + table
            + " WHERE published_at IS NULL"
            + (keys.isEmpty() ? "" : " AND routing_key IN (" + String.join(",", Collections.nCopies(keys.size(), "?")) + ")")
            + " ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED";
        pendingArguments = new Object[keys.size() + 1];
        for (int i = 0; i < keys.size(); i++) pendingArguments[i] = keys.get(i);
        pendingArguments[keys.size()] = batchSize;
        this.jdbc = jdbc;
        this.publisher = publisher;
        this.batchSize = batchSize;
        transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(transactionTimeoutSeconds);
        failures = Counter.builder("outbox_publish_failures").description("Unconfirmed publication attempts").register(metrics);
        Gauge.builder("outbox_pending_events", this, OutboxRelay::pendingCount)
            .description("Committed outbox rows awaiting publication").register(metrics);
    }

    public int relayBatch() {
        return transaction.execute(status -> {
            var pending = jdbc.query(pendingQuery,
                (rs, row) -> new PendingEvent(rs.getLong("id"), rs.getObject("event_id", UUID.class),
                    rs.getString("routing_key"), rs.getString("envelope_json")), pendingArguments);
            int published = 0;
            for (var event : pending) {
                try {
                    publisher.publish(event);
                } catch (OutboxPublishException ex) {
                    failures.increment();
                    log.warn("Outbox publication pending; event_id={}, reason={}", event.eventId(), ex.getMessage());
                    if (Thread.currentThread().isInterrupted()) throw ex;
                    if (recordAttempts) {
                        jdbc.update("UPDATE outbox_relay_events SET attempts = attempts + 1, last_error = ? WHERE id = ?",
                            ex.getMessage(), event.id());
                    }
                    // Commit earlier confirmed rows; leave this row and the rest for a later poll.
                    break;
                }
                jdbc.update("UPDATE " + table + " SET published_at = clock_timestamp() WHERE id = ?", event.id());
                published++;
            }
            return published;
        });
    }

    /** Retention uses publication time, never creation time; pending rows cannot be deleted. */
    public int purgePublishedBefore(Instant cutoff) {
        return transaction.execute(status -> jdbc.update("""
            DELETE FROM %s WHERE id IN (
                SELECT id FROM %s WHERE published_at < ?
                ORDER BY published_at, id LIMIT ? FOR UPDATE SKIP LOCKED
            )
            """.formatted(table, table), Timestamp.from(cutoff), batchSize));
    }

    private double pendingCount() {
        try {
            return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE published_at IS NULL", Long.class);
        } catch (RuntimeException ex) {
            return Double.NaN; // Unknown during DB outage; never report a false zero backlog.
        }
    }
}
