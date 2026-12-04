package ma.antifraud.risk.review;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import ma.antifraud.risk.RiskApplication;
import ma.antifraud.risk.assessment.AssessmentRequest;
import ma.antifraud.risk.assessment.RiskAssessmentService;
import ma.antifraud.risk.assessment.RiskDecisionStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;
import static ma.antifraud.risk.review.ReviewCase.FinalDecision.*;
import static ma.antifraud.risk.review.ReviewCase.Status.*;
import static ma.antifraud.risk.review.ReviewException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

/** Two real-PostgreSQL checks through Spring's method-security/transaction proxies. */
@EnabledIfEnvironmentVariable(named = "TEST_RISK_DB_URL", matches = ".+")
class ReviewPersistenceTest {
    private JdbcTemplate jdbc;
    private ReviewCaseService reviews;
    private ConfigurableApplicationContext context;
    private String schema;

    @BeforeEach
    void migrate() {
        schema = "review_check_" + UUID.randomUUID().toString().replace("-", "");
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
                "--risk.review.allowed-comments=CUSTOMER_CONFIRMED,FRAUD_CONFIRMED",
                "--logging.level.root=WARN", "--spring.main.banner-mode=off");
        reviews = context.getBean(ReviewCaseService.class);
        jdbc.update("""
            INSERT INTO decision_rules (version, probability_threshold, uncertainty_threshold, active, created_by)
            VALUES (1, 0.8, 0.25, true, 'test-only')
            """);
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
        if (jdbc != null) jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    @Test
    void rolesPaginationAndConcurrentClaimPreserveOneAnalystOwner() throws Exception {
        long id = open("T-1");
        long unclaimed = open("T-2");
        assertEquals(OPEN, as("admin", "ROLE_ADMIN", () -> reviews.get(id)).status());
        assertThrows(AccessDeniedException.class, () -> as("admin", "ROLE_ADMIN", () -> reviews.claim(id)));
        assertThrows(AccessDeniedException.class, () -> as("admin", "ROLE_ADMIN",
            () -> reviews.close(id, APPROVED, "CUSTOMER_CONFIRMED", "trace")));
        assertThrows(AccessDeniedException.class, () -> as("system", "ROLE_SYSTEM", () -> reviews.get(id)));
        assertThrows(AccessDeniedException.class, () -> as("dual-role", "ROLE_ADMIN,ROLE_ANALYST", () -> reviews.claim(id)));
        var firstPage = as("admin", "ROLE_ADMIN", () -> reviews.list(OPEN, 0, 1));
        var secondPage = as("reader", "ROLE_ANALYST", () -> reviews.list(OPEN, 1, 1));
        assertEquals(2, firstPage.totalElements());
        assertEquals(2, firstPage.totalPages());
        assertNotEquals(firstPage.content().getFirst().id(), secondPage.content().getFirst().id());
        assertEquals(0, as("admin", "ROLE_ADMIN", () -> reviews.list(CLOSED, 0, 10)).totalElements());
        assertThrows(IllegalArgumentException.class, () -> as("admin", "ROLE_ADMIN", () -> reviews.list(null, 0, 101)));
        assertCode(NOT_FOUND, () -> as("admin", "ROLE_ADMIN", () -> reviews.get(Long.MAX_VALUE)));

        var start = new CountDownLatch(2);
        Object a;
        Object b;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var left = workers.submit(claim(id, "analyst-a", start));
            var right = workers.submit(claim(id, "analyst-b", start));
            a = left.get(5, TimeUnit.SECONDS);
            b = right.get(5, TimeUnit.SECONDS);
        }
        assertTrue(List.of(a, b).contains(ALREADY_CLAIMED));
        var winner = (ReviewCase) (a instanceof ReviewCase ? a : b);
        String owner = winner.assignedAnalyst();
        String other = owner.equals("analyst-a") ? "analyst-b" : "analyst-a";
        assertEquals(winner, as(owner, "ROLE_ANALYST", () -> reviews.claim(id)));
        assertCode(NOT_OWNER, () -> as(other, "ROLE_ANALYST", () -> reviews.close(id, REJECTED, "FRAUD_CONFIRMED", "trace")));
        assertCode(NOT_ASSIGNED, () -> as(owner, "ROLE_ANALYST", () -> reviews.close(unclaimed, APPROVED, "CUSTOMER_CONFIRMED", "trace")));
        assertEquals(0, completedEvents());
        assertEquals(OPEN, as("admin", "ROLE_ADMIN", () -> reviews.get(id)).status());
    }

    @Test
    void closureAndOutboxRollbackTogetherAndConcurrentReplaysProduceOneEvent() throws Exception {
        long id = open("T-1");
        as("analyst-a", "ROLE_ANALYST", () -> reviews.claim(id));
        assertCode(INVALID_COMMENT, () -> as("analyst-a", "ROLE_ANALYST",
            () -> reviews.close(id, APPROVED, "arbitrary free text", "trace")));
        assertCode(INVALID_COMMENT, () -> as("analyst-a", "ROLE_ANALYST",
            () -> reviews.close(id, APPROVED, " \n ", "trace")));
        assertCode(COMMENT_POLICY_UNAVAILABLE, () -> new ReviewCommentPolicy("").requireAllowed("CUSTOMER_CONFIRMED"));

        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT fail_review_close CHECK (routing_key <> 'review.completed')");
        assertThrows(DataAccessException.class, () -> as("analyst-a", "ROLE_ANALYST",
            () -> reviews.close(id, APPROVED, "CUSTOMER_CONFIRMED", "trace")));
        var rolledBack = as("admin", "ROLE_ADMIN", () -> reviews.get(id));
        assertEquals(OPEN, rolledBack.status());
        assertNull(rolledBack.finalDecision());
        assertNull(rolledBack.comment());
        assertNull(rolledBack.closedAt());
        assertEquals(0, completedEvents());
        jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT fail_review_close");

        var start = new CountDownLatch(2);
        ReviewCase closed;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<ReviewCase> close = () -> {
                start.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return as("analyst-a", "ROLE_ANALYST", () -> reviews.close(id, APPROVED, " CUSTOMER_CONFIRMED ", "invalid\ntrace"));
            };
            var left = workers.submit(close);
            var right = workers.submit(close);
            closed = left.get(5, TimeUnit.SECONDS);
            assertEquals(closed, right.get(5, TimeUnit.SECONDS));
        }
        assertEquals(CLOSED, closed.status());
        assertEquals(APPROVED, closed.finalDecision());
        assertEquals("CUSTOMER_CONFIRMED", closed.comment());
        assertNotNull(closed.closedAt());
        assertEquals(1, completedEvents());
        assertEquals(closed, as("analyst-a", "ROLE_ANALYST", () -> reviews.close(id, APPROVED, "CUSTOMER_CONFIRMED", "new-trace")));
        assertCode(CONFLICT, () -> as("analyst-a", "ROLE_ANALYST", () -> reviews.close(id, REJECTED, "FRAUD_CONFIRMED", "trace")));
        assertCode(CASE_CLOSED, () -> as("analyst-a", "ROLE_ANALYST", () -> reviews.claim(id)));
        assertEquals(1, completedEvents());
        assertEquals("REVIEW", jdbc.queryForObject("SELECT decision FROM risk_decisions WHERE transaction_id='T-1'", String.class));
        assertEquals(1, as("admin", "ROLE_ADMIN", () -> reviews.list(CLOSED, 0, 10)).totalElements());

        var event = JsonMapper.builder().build().readTree(jdbc.queryForObject(
            "SELECT payload::text FROM outbox_events WHERE routing_key='review.completed'", String.class));
        assertEquals("review.completed", event.path("type").asString());
        assertEquals(1, event.path("schema_version").asInt());
        assertEquals(id, event.path("payload").path("case_id").asLong());
        assertEquals("T-1", event.path("payload").path("transaction_id").asString());
        assertEquals("analyst-a", event.path("payload").path("analyst_id").asString());
        assertEquals("APPROVED", event.path("payload").path("final_decision").asString());
        assertEquals("CUSTOMER_CONFIRMED", event.path("payload").path("comment").asString());
        assertEquals(closed.closedAt(), java.time.Instant.parse(event.path("occurred_at").asString()));
        assertTrue(event.path("trace_id").asString().matches("[A-Za-z0-9_-]{1,64}"));
        assertEquals(5, event.path("payload").size());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE routing_key='review.completed' AND published_at IS NULL", Integer.class));
    }

    private long open(String transactionId) {
        var assessments = new RiskAssessmentService(context.getBean(RiskDecisionStore.class), (request, trace) -> Optional.empty());
        return assessments.assess(new AssessmentRequest(transactionId, "C-1", Map.of("amount", 42.0)), "review-test").caseId();
    }

    private Callable<Object> claim(long id, String subject, CountDownLatch start) {
        return () -> {
            start.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            try { return as(subject, "ROLE_ANALYST", () -> reviews.claim(id)); }
            catch (ReviewException ex) { return ex.code(); }
        };
    }

    private int completedEvents() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE routing_key='review.completed'", Integer.class);
    }

    private static <T> T as(String subject, String roles, Supplier<T> action) {
        var previous = SecurityContextHolder.getContext();
        var security = SecurityContextHolder.createEmptyContext();
        security.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(subject, "test-only",
            AuthorityUtils.commaSeparatedStringToAuthorityList(roles)));
        SecurityContextHolder.setContext(security);
        try { return action.get(); }
        finally { SecurityContextHolder.setContext(previous); }
    }

    private static void assertCode(ReviewException.Code code, Runnable action) {
        assertEquals(code, assertThrows(ReviewException.class, action::run).code());
    }
}
