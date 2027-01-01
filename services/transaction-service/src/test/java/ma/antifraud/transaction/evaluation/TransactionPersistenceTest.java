package ma.antifraud.transaction.evaluation;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import ma.antifraud.transaction.TransactionApplication;
import ma.antifraud.transaction.review.*;
import ma.antifraud.transaction.web.TransactionQueries;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static ma.antifraud.transaction.evaluation.DecisionResponse.Decision.*;
import static ma.antifraud.transaction.evaluation.DecisionResponse.Reason.*;
import static ma.antifraud.transaction.evaluation.EvaluationException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

/** Focused checks against real PostgreSQL, isolated from local application data. */
@EnabledIfEnvironmentVariable(named = "TEST_TRANSACTION_DB_URL", matches = ".+")
class TransactionPersistenceTest {
    private JdbcTemplate jdbc;
    private TransactionStore store;
    private ConfigurableApplicationContext context;
    private String schema;
    private final EvaluationRequest request = request("T-1", "42", Map.of("amount", 42.0, "V1", -1.0));

    @BeforeEach
    void migrate() {
        schema = "transaction_check_" + UUID.randomUUID().toString().replace("-", "");
        var source = new DriverManagerDataSource(System.getenv("TEST_TRANSACTION_DB_URL"),
            System.getenv("TEST_TRANSACTION_DB_USER"), System.getenv("TEST_TRANSACTION_DB_PASSWORD"));
        var properties = new Properties();
        properties.setProperty("currentSchema", schema);
        source.setConnectionProperties(properties);
        jdbc = new JdbcTemplate(source);
        context = new SpringApplicationBuilder(TransactionApplication.class)
            .initializers(app -> app.getBeanFactory().registerSingleton("dataSource", source))
            .run("--server.port=0", "--server.address=127.0.0.1", "--spring.flyway.schemas=" + schema,
                "--spring.flyway.default-schema=" + schema, "--spring.datasource.username=test",
                "--spring.datasource.password=unused", "--spring.security.user.password=test-only-unused",
                "--transaction.review.enabled=false", "--transaction.recovery.enabled=false",
                "--logging.level.root=WARN", "--spring.main.banner-mode=off");
        store = context.getBean(TransactionStore.class);
    }

    @AfterEach
    void cleanup() {
        if (context != null) context.close();
        if (jdbc != null) jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    @Test
    void canonicalReplayConflictsAndReceiptRollbackDoNotCallRiskOrLeaveOrphans() {
        var customerCalls = new AtomicInteger();
        var riskCalls = new AtomicInteger();
        var service = service((customer, trace) -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(trace.matches("[A-Za-z0-9_-]{1,64}"));
            customerCalls.incrementAndGet();
            return CustomerLookup.Result.FOUND;
        }, (input, trace) -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(1, count("transactions"));
            assertEquals(1, count("idempotency_keys"));
            assertEquals("RECEIVED", status(input.transactionId()));
            riskCalls.incrementAndGet();
            return approve(input.transactionId());
        });
        var first = service.evaluate("key-1", request, "invalid\ntrace");
        assertEquals("EVALUATED", status("T-1"));
        // Numeric formatting and JSON key order must not change content identity.
        var reordered = new LinkedHashMap<String, Double>();
        reordered.put("V1", -1.0);
        reordered.put("amount", 42.0);
        var unavailable = service((customer, trace) -> { throw new AssertionError("Replay called customer"); },
            (input, trace) -> { throw new AssertionError("Replay called risk"); });
        assertEquals(first, unavailable.evaluate("key-1", request("T-1", "42.0000", reordered), "other-trace"));
        assertCode(CONFLICT, () -> unavailable.evaluate("key-1", request("T-1", "43", reordered), null));
        assertCode(CONFLICT, () -> unavailable.evaluate("key-1", request("T-2", "42", reordered), null));
        assertCode(CONFLICT, () -> unavailable.evaluate("other-key", request, null));
        assertEquals(1, customerCalls.get());
        assertEquals(1, riskCalls.get());
        assertEquals(1, count("transactions"));

        // A failed second write must roll back the receipt as well as the key.
        jdbc.execute("ALTER TABLE idempotency_keys ADD CONSTRAINT fail_key CHECK (idempotency_key <> 'fail-key')");
        assertThrows(DataAccessException.class, () -> service.evaluate("fail-key", request("T-2", "42", reordered), null));
        assertEquals(1, count("transactions"));
        assertEquals(1, count("idempotency_keys"));
        assertEquals(1, riskCalls.get());

        assertCode(CUSTOMER_NOT_FOUND, () -> service((id, trace) -> CustomerLookup.Result.NOT_FOUND,
            (input, trace) -> { throw new AssertionError("Unknown customer reached risk"); })
            .evaluate("unknown", request("T-3", "42", reordered), null));
        assertCode(CUSTOMER_UNAVAILABLE, () -> service((id, trace) -> CustomerLookup.Result.UNAVAILABLE,
            (input, trace) -> { throw new AssertionError("Customer outage reached risk"); })
            .evaluate("unavailable", request("T-4", "42", reordered), null));
        assertEquals(1, count("transactions"));
        assertThrows(IllegalArgumentException.class, () -> request("T-5", "0.00001", reordered));
        assertThrows(IllegalArgumentException.class, () -> request("T-5", "1000000000000000", reordered));
        assertThrows(IllegalArgumentException.class, () -> request("T-5", "42", Map.of("V1", Double.NaN)));
    }

    @Test
    void concurrentFirstSubmissionsHaveOneLiveClaimAndDuplicateKeysCannotCreateOrphans() throws Exception {
        var customersEntered = new CountDownLatch(2);
        var riskEntered = new CountDownLatch(1);
        var releaseRisk = new CountDownLatch(1);
        var rejected = new CountDownLatch(1);
        var riskCalls = new AtomicInteger();
        var service = service((id, trace) -> {
            customersEntered.countDown();
            await(customersEntered);
            return CustomerLookup.Result.FOUND;
        }, (input, trace) -> {
            riskCalls.incrementAndGet();
            riskEntered.countDown();
            await(releaseRisk);
            return approve(input.transactionId());
        });
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.concurrent.Callable<Object> submit = () -> {
                try { return service.evaluate("key-1", request, "trace"); }
                catch (EvaluationException ex) { rejected.countDown(); return ex.code(); }
            };
            var a = workers.submit(submit);
            var b = workers.submit(submit);
            try {
                assertTrue(riskEntered.await(5, TimeUnit.SECONDS));
                assertTrue(rejected.await(5, TimeUnit.SECONDS));
                assertEquals(1, count("transactions"));
                assertEquals(1, riskCalls.get());
            } finally { releaseRisk.countDown(); }
            var outcomes = java.util.List.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
            assertTrue(outcomes.contains(IN_PROGRESS));
            assertTrue(outcomes.contains(approve("T-1")));
        }

        // Race two different transactions for one new key; the loser's new row rolls back.
        var entered = new CountDownLatch(2);
        var racing = service((id, trace) -> {
            entered.countDown(); await(entered); return CustomerLookup.Result.FOUND;
        }, (input, trace) -> approve(input.transactionId()));
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> racing.evaluate("shared-key", request("T-A", "1", Map.of("a", 1.0)), null));
            var b = workers.submit(() -> racing.evaluate("shared-key", request("T-B", "1", Map.of("a", 1.0)), null));
            int conflicts = 0;
            for (var future : java.util.List.of(a, b)) {
                try { future.get(5, TimeUnit.SECONDS); }
                catch (java.util.concurrent.ExecutionException ex) {
                    assertInstanceOf(EvaluationException.class, ex.getCause());
                    assertEquals(CONFLICT, ((EvaluationException) ex.getCause()).code());
                    conflicts++;
                }
            }
            assertEquals(1, conflicts);
        }
        assertEquals(2, count("transactions"));
        assertEquals(2, count("idempotency_keys"));
    }

    @Test
    void lostRiskResponseAndCompletionFailureResumeWhileExpiredClaimsFenceLateWorkers() {
        var persistedDecision = new DecisionResponse("T-1", REVIEW, null, null, null, FALLBACK);
        var service = service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> {
            // Simulate risk committing its idempotent decision before its response is lost.
            throw new EvaluationException(RISK_UNAVAILABLE);
        });
        assertCode(RISK_UNAVAILABLE, () -> service.evaluate("key-1", request, null));
        assertEquals("RECEIVED", status("T-1"));
        assertNull(jdbc.queryForObject("SELECT evaluation_token FROM idempotency_keys WHERE idempotency_key='key-1'", UUID.class));
        var resume = service((id, trace) -> { throw new AssertionError("Resume repeated admission lookup"); },
            (input, trace) -> persistedDecision);
        // A failed response write must roll back the status change and release the claim.
        jdbc.execute("ALTER TABLE idempotency_keys ADD CONSTRAINT fail_completion CHECK (response_json IS NULL)");
        assertThrows(DataAccessException.class, () -> resume.evaluate("key-1", request, null));
        assertEquals("RECEIVED", status("T-1"));
        jdbc.execute("ALTER TABLE idempotency_keys DROP CONSTRAINT fail_completion");
        assertEquals(persistedDecision, resume.evaluate("key-1", request, null));
        assertEquals("PENDING_REVIEW", status("T-1"));
        jdbc.update("UPDATE transactions SET status = 'FINALIZED' WHERE transaction_id = 'T-1'");
        assertEquals(persistedDecision, resume.evaluate("key-1", request, null));
        assertEquals("FINALIZED", status("T-1")); // Replay must not undo a later review status.

        var abandoned = request("T-2", "1", Map.of("a", 1.0));
        var old = store.acquire("key-2", abandoned, store.fingerprint(abandoned), Duration.ofSeconds(30));
        assertCode(IN_PROGRESS, () -> store.acquire("key-2", abandoned, store.fingerprint(abandoned), Duration.ofSeconds(30)));
        jdbc.update("UPDATE idempotency_keys SET evaluation_lease_until = clock_timestamp() - interval '1 second' WHERE idempotency_key = 'key-2'");
        var current = store.acquire("key-2", abandoned, store.fingerprint(abandoned), Duration.ofSeconds(30));
        assertCode(IN_PROGRESS, () -> store.complete("key-2", "T-2", old.token(), approve("T-2")));
        store.release("key-2", old.token());
        assertEquals(current.token(), jdbc.queryForObject("SELECT evaluation_token FROM idempotency_keys WHERE idempotency_key='key-2'", UUID.class));
        var blocked = new DecisionResponse("T-2", BLOCK, 0.9, 0.1, "test-v1", HIGH_PROBABILITY);
        assertEquals(blocked, store.complete("key-2", "T-2", current.token(), blocked));
        assertEquals(blocked, store.complete("key-2", "T-2", old.token(), approve("T-2")));
        assertEquals("EVALUATED", status("T-2"));

        var invalid = service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> approve("wrong-id"));
        assertCode(INVALID_RISK_RESPONSE, () -> invalid.evaluate("key-3", request("T-3", "1", Map.of("a", 1.0)), null));
        assertEquals("RECEIVED", status("T-3"));
    }


    @Test
    void reviewCompletionIsAtomicConcurrentAndPreservesOriginalAssessment() throws Exception {
        var reviews = context.getBean(ReviewCompletionService.class);
        var response = new DecisionResponse("T-1", REVIEW, null, null, null, FALLBACK);
        var evaluations = service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> response);
        evaluations.evaluate("key-1", request, "trace");
        var event = review("T-1", 1, "APPROVED");
        // Force the final business write to fail after the inbox/metadata writes.
        jdbc.execute("ALTER TABLE transactions ADD CONSTRAINT fail_finalize CHECK (status <> 'FINALIZED')");
        assertThrows(DataAccessException.class, () -> reviews.accept(event));
        assertEquals("PENDING_REVIEW", status("T-1"));
        assertEquals(0, count("processed_events"));
        assertEquals(0, count("transaction_reviews"));
        jdbc.execute("ALTER TABLE transactions DROP CONSTRAINT fail_finalize");
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> { await(start); reviews.accept(event); });
            var b = workers.submit(() -> { await(start); reviews.accept(event); });
            start.countDown();
            a.get(5, TimeUnit.SECONDS); b.get(5, TimeUnit.SECONDS);
        }
        assertEquals("FINALIZED", status("T-1"));
        assertEquals(1, count("processed_events"));
        assertEquals(1, count("transaction_reviews"));
        assertEquals(response, evaluations.evaluate("key-1", request, "trace"));
        var view = context.getBean(TransactionQueries.class).get("T-1");
        assertEquals("APPROVED", view.review().finalDecision());
        assertEquals(response, view.assessment());
        assertEquals(view, context.getBean(TransactionQueries.class).list(TransactionQueries.Status.FINALIZED, "C-1", 0, 1).content().getFirst());
        assertThrows(InvalidReviewEventException.class, () -> reviews.accept(new ReviewCompleted(event.eventId(),
            "T-1", 1, "REJECTED", event.occurredAt(), "trace")));
        assertThrows(InvalidReviewEventException.class, () -> reviews.accept(review("T-1", 1, "REJECTED")));
        assertThrows(InvalidReviewEventException.class, () -> reviews.accept(review("missing", 2, "APPROVED")));
        assertEquals(1, count("processed_events"));
        // Even an equivalent event with a new ID cannot apply the business transition twice.
        reviews.accept(review("T-1", 1, "APPROVED"));
        assertEquals(2, count("processed_events"));
        assertEquals(1, count("transaction_reviews"));
    }

    @Test
    void earlyReviewSurvivesLostResponseAndRacesEvaluationCompletion() throws Exception {
        var reviews = context.getBean(ReviewCompletionService.class);
        var event = review("T-1", 1, "REJECTED");
        var response = new DecisionResponse("T-1", REVIEW, null, null, null, FALLBACK);
        var failed = service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> {
            reviews.accept(event); // Risk has committed its review while transaction still holds RECEIVED.
            throw new EvaluationException(RISK_UNAVAILABLE);
        });
        assertCode(RISK_UNAVAILABLE, () -> failed.evaluate("key-1", request, "trace"));
        assertEquals("RECEIVED", status("T-1"));
        assertEquals(1, count("processed_events"));
        var resume = service((id, trace) -> { throw new AssertionError("Repeated admission"); }, (input, trace) -> response);
        assertEquals(response, resume.evaluate("key-1", request, "trace"));
        assertEquals("FINALIZED", status("T-1"));
        assertEquals("REJECTED", context.getBean(TransactionQueries.class).get("T-1").review().finalDecision());
        reviews.accept(event);

        // Race both writers on separate connections, including both approved/rejected closures.
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 2; i <= 7; i++) {
                String id = "T-" + i, key = "key-" + i;
                var input = request(id, "1", Map.of("a", 1.0));
                var claim = store.acquire(key, input, store.fingerprint(input), Duration.ofSeconds(30));
                var completion = review(id, i, i % 2 == 0 ? "APPROVED" : "REJECTED");
                var start = new CountDownLatch(1);
                var a = workers.submit(() -> { await(start); reviews.accept(completion); });
                var b = workers.submit(() -> { await(start); return store.complete(key, id, claim.token(),
                    new DecisionResponse(id, REVIEW, null, null, null, FALLBACK)); });
                start.countDown(); a.get(5, TimeUnit.SECONDS); b.get(5, TimeUnit.SECONDS);
                assertEquals("FINALIZED", status(id));
            }
        }
        var approved = request("approved", "1", Map.of("a", 1.0));
        service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> approve(input.transactionId()))
            .evaluate("approved", approved, "trace");
        assertThrows(InvalidReviewEventException.class, () -> reviews.accept(review("approved", 8, "APPROVED")));
        assertEquals("EVALUATED", status("approved"));
        assertEquals(7, count("processed_events"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TEST_RABBIT_HOST", matches = ".+")
    void brokerDeliveryRetriesDatabaseFailureDeduplicatesAndDeadLettersBadData() throws Exception {
        var connection = new CachingConnectionFactory(System.getenv("TEST_RABBIT_HOST"),
            Integer.parseInt(System.getenv().getOrDefault("TEST_RABBIT_PORT", "5672")));
        connection.setUsername(System.getenv("TEST_RABBIT_USER"));
        connection.setPassword(System.getenv("TEST_RABBIT_PASSWORD"));
        connection.setVirtualHost(System.getenv().getOrDefault("TEST_RABBIT_VHOST", "fraud"));
        var admin = new RabbitAdmin(connection);
        var rabbit = new RabbitTemplate(connection);
        String name = "review-check-" + UUID.randomUUID();
        var listener = new ReviewMessageListener(context.getBean(ReviewCompletionService.class),
            context.getBean(JsonMapper.class), Duration.ofMillis(100), Duration.ofMillis(200));
        var container = new ReviewConsumerConfiguration().reviewContainer(connection, listener, name);
        try {
            admin.declareExchange(new TopicExchange(name, true, false));
            admin.declareExchange(new DirectExchange(name + ".dlx", true, false));
            admin.declareQueue(new Queue(name + ".dlq", true));
            admin.declareQueue(new Queue(name, true, false, false, Map.of("x-dead-letter-exchange", name + ".dlx",
                "x-dead-letter-routing-key", "invalid")));
            admin.declareBinding(new Binding(name, Binding.DestinationType.QUEUE, name, "review.completed", null));
            admin.declareBinding(new Binding(name + ".dlq", Binding.DestinationType.QUEUE, name + ".dlx", "invalid", null));
            var response = new DecisionResponse("T-1", REVIEW, null, null, null, FALLBACK);
            service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> response).evaluate("key-1", request, "trace");
            var event = review("T-1", 1, "APPROVED");
            var body = context.getBean(JsonMapper.class).writeValueAsBytes(Map.of("event_id", event.eventId().toString(),
                "type", "review.completed", "schema_version", 1, "trace_id", "broker-trace", "occurred_at", event.occurredAt().toString(),
                "payload", Map.of("transaction_id", "T-1", "case_id", 1, "final_decision", "APPROVED", "unknown_future_field", true)));
            // Poison sender type metadata must have no effect on our explicit JSON decoder.
            var props = new MessageProperties();
            props.setHeader("__TypeId__", "untrusted.sender.Class");
            props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            jdbc.execute("ALTER TABLE transactions ADD CONSTRAINT broker_retry CHECK (status <> 'FINALIZED')");
            container.afterPropertiesSet(); container.start();
            rabbit.send(name, "review.completed", new Message(body, props));
            Thread.sleep(500);
            assertEquals("PENDING_REVIEW", status("T-1"));
            assertEquals(0, count("processed_events"));
            assertNull(rabbit.receive(name + ".dlq"));
            jdbc.execute("ALTER TABLE transactions DROP CONSTRAINT broker_retry");
            eventually(() -> "FINALIZED".equals(status("T-1")));
            // Simulate publish-before-marker redelivery with the identical event ID.
            rabbit.send(name, "review.completed", new Message(body, props));
            rabbit.send(name, "review.completed", new Message("{bad json".getBytes(java.nio.charset.StandardCharsets.UTF_8), props));
            rabbit.send(name, "review.completed", new Message(new String(body, java.nio.charset.StandardCharsets.UTF_8)
                .replace("APPROVED", "REJECTED").getBytes(java.nio.charset.StandardCharsets.UTF_8), props));
            eventually(() -> admin.getQueueInfo(name + ".dlq").getMessageCount() == 2);
            assertEquals(1, count("processed_events"));
            assertEquals(1, count("transaction_reviews"));
            assertEquals(response, context.getBean(TransactionQueries.class).get("T-1").assessment());
        } finally {
            listener.stop(); container.stop(); container.destroy();
            admin.deleteQueue(name); admin.deleteQueue(name + ".dlq");
            admin.deleteExchange(name); admin.deleteExchange(name + ".dlx");
            connection.destroy();
        }
    }

    @Test
    void backgroundRecoveryUsesTheOriginalReceiptAndFencesCompetingWorkers() throws Exception {
        var original = new EvaluationRequest("T-recovery", "C-1", new BigDecimal("42"), "MAD",
            Instant.parse("2026-12-27T14:48:42.123456789Z"), Map.of("V1", -1.25, "Amount", 42.0));
        var decision = new DecisionResponse(original.transactionId(), REVIEW, null, null, null, FALLBACK);
        var unavailable = service((id, trace) -> CustomerLookup.Result.FOUND, (input, trace) -> {
            throw new EvaluationException(RISK_UNAVAILABLE);
        });
        String key = "original-idempotency-key";
        assertCode(RISK_UNAVAILABLE, () -> unavailable.evaluate(key, original, "client"));

        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var recovery = service((id, trace) -> { throw new AssertionError("Already admitted"); }, (input, trace) -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(original.transactionId(), input.transactionId());
            assertEquals(original.customerId(), input.customerId());
            assertEquals(original.features(), input.features());
            calls.incrementAndGet();
            entered.countDown();
            await(finish);
            return decision;
        });
        var retryDelay = Duration.ofSeconds(30);
        recovery.recoverOne(retryDelay);
        assertEquals(0, calls.get());
        String ageAttempt = "UPDATE idempotency_keys SET last_attempt_at = now() - interval '1 hour' WHERE idempotency_key = ?";
        jdbc.update(ageAttempt, key);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> recovery.recoverOne(retryDelay));
            try {
                await(entered);
                jdbc.update(ageAttempt, key);
                recovery.recoverOne(retryDelay);
                assertCode(IN_PROGRESS, () -> recovery.evaluate(key, original, "client-retry"));
            } finally {
                finish.countDown();
            }
            first.get(5, TimeUnit.SECONDS);
        }
        assertEquals("PENDING_REVIEW", status(original.transactionId()));
        recovery.recoverOne(retryDelay);
        // The client can replay its original nanosecond timestamp even though PostgreSQL stores microseconds.
        assertEquals(decision, recovery.evaluate(key, original, "client-retry"));
        assertEquals(1, calls.get());
        assertEquals(1, count("transactions"));
    }

    private static ReviewCompleted review(String transaction, long caseId, String decision) {
        return new ReviewCompleted(UUID.randomUUID(), transaction, caseId, decision,
            Instant.parse("2026-11-07T13:00:00Z"), "review-trace");
    }

    private static void eventually(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) fail("Timed out waiting for broker delivery");
            Thread.sleep(25);
        }
    }

    private TransactionEvaluationService service(CustomerLookup customers, RiskAssessor risk) {
        return new TransactionEvaluationService(store, customers, risk, Duration.ofSeconds(30));
    }

    private static EvaluationRequest request(String id, String amount, Map<String, Double> features) {
        return new EvaluationRequest(id, "C-1", new BigDecimal(amount), "MAD", Instant.parse("2026-11-07T12:00:00Z"), features);
    }

    private static DecisionResponse approve(String id) {
        return new DecisionResponse(id, APPROVE, 0.1, 0.1, "test-v1", LOW_RISK);
    }

    private int count(String table) { return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class); }
    private String status(String id) { return jdbc.queryForObject("SELECT status FROM transactions WHERE transaction_id = ?", String.class, id); }
    private static void assertCode(EvaluationException.Code code, Runnable action) {
        assertEquals(code, assertThrows(EvaluationException.class, action::run).code());
    }
    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new AssertionError(ex); }
    }
}
