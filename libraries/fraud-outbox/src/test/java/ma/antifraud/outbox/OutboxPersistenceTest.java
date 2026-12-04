package ma.antifraud.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "TEST_RISK_DB_URL", matches = ".+")
class OutboxPersistenceTest {
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private TransactionTemplate business;
    private OutboxWriter writer;
    private String schema;
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();

    @BeforeEach
    void setup() {
        schema = "outbox_check_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(System.getenv("TEST_RISK_DB_URL"),
            System.getenv("TEST_RISK_DB_USER"), System.getenv("TEST_RISK_DB_PASSWORD"));
        var properties = new Properties();
        properties.setProperty("currentSchema", schema);
        source.setConnectionProperties(properties);
        jdbc = new JdbcTemplate(source);
        jdbc.execute("CREATE SCHEMA " + schema);
        new ResourceDatabasePopulator(new ClassPathResource("outbox/schema.sql")).execute(source);
        jdbc.execute("CREATE TABLE business_data (id INTEGER PRIMARY KEY)");
        transactions = new DataSourceTransactionManager(source);
        business = new TransactionTemplate(transactions);
        writer = new OutboxWriter(jdbc, JsonMapper.builder().build());
    }

    @AfterEach
    void cleanup() {
        if (jdbc != null) jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        metrics.close();
    }

    @Test
    void enforcesProducerTransactionAndRetainsEventsAcrossFailureAndRedelivery() {
        var event = event();
        assertThrows(IllegalTransactionStateException.class, () -> writer.write(event));
        assertThrows(IllegalStateException.class, () -> business.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO business_data VALUES (1)");
            writer.write(event);
            throw new IllegalStateException("business rollback");
        }));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM business_data", Integer.class));
        assertEquals(0, pending());
        business.executeWithoutResult(status -> writer.write(event));
        var unavailable = relay(row -> { throw new OutboxPublishException("Test broker outage"); }, metrics, 10);
        assertEquals(0, unavailable.relayBatch());
        assertEquals(1, pending());
        assertEquals(1.0, metrics.get("outbox_publish_failures").counter().count());
        assertEquals(1.0, metrics.get("outbox_pending_events").gauge().value());

        var delivered = new ArrayList<PendingEvent>();
        var recovered = relay(delivered::add, new SimpleMeterRegistry(), 10);
        // Simulate broker acceptance followed by failure to persist the published marker.
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT simulate_crash CHECK (published_at IS NULL)");
        assertThrows(DataAccessException.class, recovered::relayBatch);
        assertEquals(1, pending());
        jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT simulate_crash");
        assertEquals(1, recovered.relayBatch());
        assertEquals(2, delivered.size());
        assertEquals(delivered.getFirst(), delivered.getLast());
        assertEquals(event.eventId(), delivered.getFirst().eventId());
        assertEquals(0, recovered.relayBatch());

        jdbc.update("UPDATE outbox_events SET published_at = now() - interval '10 days'");
        business.executeWithoutResult(status -> writer.write(event()));
        jdbc.update("UPDATE outbox_events SET created_at = now() - interval '20 days' WHERE published_at IS NULL");
        assertEquals(1, recovered.purgePublishedBefore(Instant.now().minus(7, ChronoUnit.DAYS)));
        assertEquals(1, pending()); // Old pending rows must survive retention.
    }

    @Test
    void competingRelaysSkipLockedRowsAndOnlyMarkConfirmedMessages() throws Exception {
        business.executeWithoutResult(status -> { writer.write(event()); writer.write(event()); });
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new ArrayList<PendingEvent>();
        var second = new ArrayList<PendingEvent>();
        var a = relay(row -> {
            first.add(row);
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Relay was not released");
            } catch (InterruptedException ex) { throw new AssertionError(ex); }
        }, metrics, 1);
        var b = relay(second::add, new SimpleMeterRegistry(), 1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var blocked = workers.submit(a::relayBatch);
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(2, pending()); // Publishing has not yet returned a confirmation.
                assertEquals(1, workers.submit(b::relayBatch).get(3, TimeUnit.SECONDS));
                assertEquals(1, pending());
            } finally {
                release.countDown();
            }
            assertEquals(1, blocked.get(5, TimeUnit.SECONDS));
        }
        assertNotEquals(first.getFirst().eventId(), second.getFirst().eventId());
        assertEquals(0, pending());
        // A failure later in a batch must leave only unconfirmed rows pending.
        business.executeWithoutResult(status -> { writer.write(event()); writer.write(event()); });
        var attempts = new ArrayList<PendingEvent>();
        var partial = relay(row -> {
            attempts.add(row);
            if (attempts.size() == 2) throw new OutboxPublishException("Test failure after first confirm");
        }, new SimpleMeterRegistry(), 2);
        assertEquals(1, partial.relayBatch());
        assertEquals(1, pending());
    }

    @Test
    void filteredRelaySkipsOlderUnroutedEventsWithoutMarkingOrRemovingThem() {
        var review = new OutboxEvent(UUID.randomUUID(), "review.completed", "review.completed", 1,
            Instant.now(), "test-trace", Map.of("transaction_id", "test-1"));
        business.executeWithoutResult(status -> {
            writer.write(event());
            writer.write(event());
            writer.write(review);
        });
        var delivered = new ArrayList<PendingEvent>();
        var filtered = new OutboxRelay(jdbc, transactions, delivered::add, metrics, 1, 10,
            List.of("review.completed"));
        assertEquals(1, filtered.relayBatch()); // Filter must apply before LIMIT, not after reading a batch.
        assertEquals(review.eventId(), delivered.getFirst().eventId());
        assertEquals(0, filtered.relayBatch());
        assertEquals(2, pending());
        assertEquals(2.0, metrics.get("outbox_pending_events").gauge().value());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NOT NULL", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM outbox_events", Integer.class));
        // Removing the filter allows the preserved backlog to be published later.
        assertEquals(2, relay(delivered::add, new SimpleMeterRegistry(), 10).relayBatch());
        assertEquals(0, pending());
    }

    private OutboxRelay relay(ConfirmedPublisher publisher, SimpleMeterRegistry registry, int batchSize) {
        return new OutboxRelay(jdbc, transactions, publisher, registry, batchSize, 10);
    }

    private int pending() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class);
    }

    private OutboxEvent event() {
        return new OutboxEvent(UUID.randomUUID(), "test.created", "TestCreated", 1,
            Instant.now(), "test-trace", Map.of("transaction_id", "test-1"));
    }
}
