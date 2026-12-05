package ma.antifraud.risk.assessment;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import ma.antifraud.risk.RiskApplication;
import ma.antifraud.risk.domain.DecisionEngine.*;
import ma.antifraud.risk.ml.MlClient;
import ma.antifraud.risk.ml.MlContractException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** Opt-in real PostgreSQL check. Creates/drops only its own randomly named schema. */
@EnabledIfEnvironmentVariable(named = "TEST_RISK_DB_URL", matches = ".+")
class RiskPersistenceTest {
    private JdbcTemplate jdbc;
    private RiskDecisionStore store;
    private String schema;
    private ConfigurableApplicationContext context;
    private final AssessmentRequest request = new AssessmentRequest("T-1", "C-1", Map.of("amount", 42.0));

    @BeforeEach
    void migrate() {
        schema = "risk_check_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(System.getenv("TEST_RISK_DB_URL"),
            System.getenv("TEST_RISK_DB_USER"), System.getenv("TEST_RISK_DB_PASSWORD"));
        var properties = new Properties();
        properties.setProperty("currentSchema", schema);
        source.setConnectionProperties(properties);
        jdbc = new JdbcTemplate(source);
        context = new SpringApplicationBuilder(RiskApplication.class)
            .initializers(app -> app.getBeanFactory().registerSingleton("dataSource", source))
            .run("--server.port=0", "--server.address=127.0.0.1", "--spring.flyway.schemas=" + schema,
                "--spring.flyway.default-schema=" + schema, "--spring.datasource.username=test",
                "--spring.datasource.password=unused", "--spring.security.user.password=test-only-unused",
                "--logging.level.root=WARN", "--spring.main.banner-mode=off");
        store = context.getBean(RiskDecisionStore.class);
    }

    @AfterEach
    void cleanup() {
        if (context != null) context.close();
        if (jdbc != null) jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    private void seedRules() {
        jdbc.update("""
            INSERT INTO decision_rules (version, probability_threshold, uncertainty_threshold, active, created_by)
            VALUES (1, 0.8, 0.25, true, 'test-only')
            """);
    }

    @Test
    void concurrentAssessmentsCommitOneDecisionAndReplayWithoutMlOrActiveRules() throws Exception {
        seedRules();
        var entered = new CountDownLatch(2);
        MlClient ml = (input, trace) -> {
            entered.countDown();
            try {
                if (!entered.await(3, TimeUnit.SECONDS)) throw new AssertionError("Second request did not reach ML");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError(ex);
            }
            return Optional.of(new Prediction(0.99, 0.31, "test-v1", 12));
        };
        var service = new RiskAssessmentService(store, ml);
        StoredAssessment first;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> service.assess(request, "trace-1"));
            var b = workers.submit(() -> service.assess(request, "trace-2"));
            first = a.get(10, TimeUnit.SECONDS);
            assertEquals(first, b.get(10, TimeUnit.SECONDS));
        }
        assertEquals(Decision.REVIEW, first.decision());
        assertNotNull(first.caseId());
        assertEquals(1, count("risk_decisions"));
        assertEquals(1, count("review_cases"));
        assertEquals(2, count("outbox_events"));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Integer.class));
        assertEquals(2, jdbc.queryForObject("""
            SELECT count(*) FROM outbox_events WHERE payload->>'event_id' = event_id::text
                AND payload->>'type' = routing_key AND payload->>'schema_version' = '1'
                AND payload->>'trace_id' IN ('trace-1', 'trace-2')
            """, Integer.class));
        jdbc.update("UPDATE decision_rules SET active = false, probability_threshold = 0.1");
        var replay = new RiskAssessmentService(store, (input, trace) -> { throw new AssertionError("Replay called ML"); });
        assertEquals(first, replay.assess(request, "trace-3"));
        assertEquals(0.8, store.find("T-1").orElseThrow().probabilityThreshold());
        assertEquals(2, count("outbox_events"));
    }

    @Test
    void missingRulesAndInvalidMlWriteNothingAndOutboxFailureRollsBackThenFallbackCanResume() {
        // Use the real configured client/engine with an open circuit, without calling external ML.
        context.getBean(CircuitBreaker.class).transitionToOpenStateFor(Duration.ofMinutes(5));
        var fallback = context.getBean(RiskAssessmentService.class);
        assertThrows(RulesUnavailableException.class, () -> fallback.assess(request, null));
        seedRules();
        var invalid = new RiskAssessmentService(store, (input, trace) -> { throw new MlContractException("invalid"); });
        assertThrows(MlContractException.class, () -> invalid.assess(request, null));
        assertEquals(0, count("risk_decisions"));
        // Fail the second event after the decision, case and first event have been inserted.
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT fail_review CHECK (routing_key <> 'transaction.review')");
        assertThrows(DataAccessException.class, () -> fallback.assess(request, null));
        assertEquals(0, count("risk_decisions"));
        assertEquals(0, count("review_cases"));
        assertEquals(0, count("outbox_events"));
        jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT fail_review");
        var result = fallback.assess(request, "invalid\ntrace");
        assertEquals(Reason.FALLBACK, result.reason());
        assertNull(result.probability());
        assertNull(result.uncertainty());
        assertNull(result.modelVersion());
        assertNull(result.inferenceMs());
        assertNotNull(result.caseId());
        String event = jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE routing_key = 'transaction.evaluated'", String.class);
        var json = JsonMapper.builder().build().readTree(event);
        assertTrue(json.path("payload").path("probability").isNull());
        assertTrue(json.path("trace_id").asString().matches("[A-Za-z0-9_-]{1,64}"));
        for (double probability : new double[] {0.1, 0.9}) {
            var normal = new RiskAssessmentService(store, (input, trace) -> Optional.of(new Prediction(probability, 0.1, "v1", 1)));
            assertNull(normal.assess(new AssessmentRequest("T-" + probability, "C-1", Map.of("amount", 1.0)), "trace").caseId());
        }
        assertEquals(3, count("risk_decisions"));
        assertEquals(1, count("review_cases"));
        assertEquals(5, count("outbox_events"));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_RABBIT_HOST", matches = ".+")
    void enabledScheduledRelayPublishesCommittedRiskEvents() throws Exception {
        var broker = new CachingConnectionFactory(System.getenv("TEST_RABBIT_HOST"),
            Integer.parseInt(System.getenv().getOrDefault("TEST_RABBIT_PORT", "5672")));
        broker.setUsername(System.getenv("TEST_RABBIT_USER"));
        broker.setPassword(System.getenv("TEST_RABBIT_PASSWORD"));
        broker.setVirtualHost(System.getenv().getOrDefault("TEST_RABBIT_VHOST", "fraud"));
        String exchange = "risk.check." + UUID.randomUUID();
        String queue = exchange + ".q";
        var channel = broker.createConnection().createChannel(false);
        try {
            channel.exchangeDeclare(exchange, "topic", true);
            channel.queueDeclare(queue, true, false, false, null);
            channel.queueBind(queue, exchange, "#");
            context.close();
            context = new SpringApplicationBuilder(RiskApplication.class)
                .initializers(app -> app.getBeanFactory().registerSingleton("dataSource", jdbc.getDataSource()))
                .run("--server.port=0", "--server.address=127.0.0.1", "--spring.flyway.schemas=" + schema,
                    "--spring.flyway.default-schema=" + schema, "--spring.datasource.username=test",
                    "--spring.datasource.password=unused", "--spring.security.user.password=test-only-unused",
                    "--logging.level.root=WARN", "--spring.main.banner-mode=off", "--outbox.enabled=true",
                    "--outbox.exchange=" + exchange, "--outbox.poll-interval=100ms",
                    "--outbox.rabbit.host=" + System.getenv("TEST_RABBIT_HOST"),
                    "--outbox.rabbit.port=" + System.getenv().getOrDefault("TEST_RABBIT_PORT", "5672"),
                    "--outbox.rabbit.username=" + System.getenv("TEST_RABBIT_USER"),
                    "--outbox.rabbit.password=" + System.getenv("TEST_RABBIT_PASSWORD"),
                    "--outbox.rabbit.virtual-host=" + System.getenv().getOrDefault("TEST_RABBIT_VHOST", "fraud"));
            seedRules();
            var service = new RiskAssessmentService(context.getBean(RiskDecisionStore.class),
                (input, trace) -> Optional.empty());
            service.assess(request, "relay-trace");
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NOT NULL", Integer.class)));
            assertEquals(2, channel.queueDeclarePassive(queue).getMessageCount());
            var ids = jdbc.queryForList("SELECT event_id::text FROM outbox_events", String.class);
            for (int i = 0; i < 2; i++) {
                var message = channel.basicGet(queue, true);
                assertTrue(ids.contains(message.getProps().getMessageId()));
                var json = JsonMapper.builder().build().readTree(message.getBody());
                assertEquals("relay-trace", json.path("trace_id").asString());
                assertEquals("T-1", json.path("payload").path("transaction_id").asString());
            }
        } finally {
            context.close();
            try { channel.queueDelete(queue); channel.exchangeDelete(exchange); channel.close(); }
            finally { broker.destroy(); }
        }
    }
}
