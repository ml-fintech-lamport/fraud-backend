package ma.antifraud.risk.rules;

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
import ma.antifraud.risk.domain.DecisionEngine.Decision;
import ma.antifraud.risk.domain.DecisionEngine.Prediction;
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
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Two PostgreSQL checks exercise real method-security and transaction proxies, with no seeded business thresholds. */
@EnabledIfEnvironmentVariable(named = "TEST_RISK_DB_URL", matches = ".+")
class DecisionRulesPersistenceTest {
    private JdbcTemplate jdbc;
    private DecisionRulesService rules;
    private ConfigurableApplicationContext context;
    private String schema;

    @BeforeEach
    void migrate() {
        schema = "rules_check_" + UUID.randomUUID().toString().replace("-", "");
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
        rules = context.getBean(DecisionRulesService.class);
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        if (context != null) context.close();
        if (jdbc != null) jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }

    @Test
    void authorizedVersionChangesAreAtomicAndPreserveEarlierAssessments() {
        var thresholds = new RuleThresholds(0.8, 0.25);
        assertThrows(AuthenticationCredentialsNotFoundException.class, () -> rules.update(thresholds, "trace"));
        assertThrows(AccessDeniedException.class, () -> as("reader", "ROLE_ANALYST", () -> rules.update(thresholds, "trace")));
        assertThrows(AccessDeniedException.class, () -> as("system", "ROLE_SYSTEM", () -> rules.list(0, 10)));
        assertThrows(AccessDeniedException.class, () -> as("system", "ROLE_SYSTEM", () -> rules.update(thresholds, "trace")));
        assertThrows(IllegalArgumentException.class, () -> as("bad author", "ROLE_ADMIN", () -> rules.update(thresholds, "trace")));
        assertThrows(IllegalArgumentException.class, () -> new RuleThresholds(null, 0.25));
        assertThrows(IllegalArgumentException.class, () -> new RuleThresholds(0.8, null));
        for (double invalid : new double[] {-0.01, 1.01, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new RuleThresholds(invalid, 0.25));
            assertThrows(IllegalArgumentException.class, () -> new RuleThresholds(0.8, invalid));
        }
        var empty = as("reader", "ROLE_ANALYST", () -> rules.list(0, 10));
        assertNull(empty.active());
        assertEquals(0, empty.totalElements());
        assertEquals(0, events());

        rejectEvents();
        assertThrows(DataAccessException.class, () -> update(thresholds));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM decision_rules", Integer.class));
        allowEvents();
        var first = update(thresholds);
        assertEquals(1, first.version());
        assertEquals("admin", first.createdBy());
        assertEquals(first, update(thresholds));
        assertEquals(1, events());

        var store = context.getBean(RiskDecisionStore.class);
        var assessments = new RiskAssessmentService(store,
            (request, trace) -> Optional.of(new Prediction(0.6, 0.1, "test-model", 4)));
        var request = new AssessmentRequest("T-before-rules-change", "C-1", Map.of("amount", 42.0));
        var original = assessments.assess(request, "trace");
        assertEquals(Decision.APPROVE, original.decision());

        rejectEvents();
        assertThrows(DataAccessException.class, () -> update(new RuleThresholds(0.5, 0.2)));
        assertEquals(1, store.activeRules().version());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM decision_rules", Integer.class));
        assertEquals(1, events());
        allowEvents();
        var second = update(new RuleThresholds(0.5, 0.2));
        assertEquals(2, second.version());
        assertEquals(2, store.activeRules().version());
        assertEquals(original, assessments.assess(request, "replay-trace"));
        assertEquals(0.8, original.probabilityThreshold());
        assertEquals(Decision.BLOCK, assessments.assess(
            new AssessmentRequest("T-after-rules-change", "C-1", Map.of("amount", 42.0)), "trace").decision());

        var page = as("reader", "ROLE_ANALYST", () -> rules.list(0, 1));
        assertEquals(second, page.active());
        assertEquals(List.of(second), page.content());
        assertEquals(2, page.totalElements());
        assertEquals(2, page.totalPages());
        var historical = as("admin", "ROLE_ADMIN", () -> rules.list(1, 1)).content().getFirst();
        assertFalse(historical.active());
        assertEquals(first.probabilityThreshold(), historical.probabilityThreshold());
        assertEquals(first.uncertaintyThreshold(), historical.uncertaintyThreshold());
        assertEquals(first.createdAt(), historical.createdAt());
        assertEquals(first.createdBy(), historical.createdBy());
        assertThrows(IllegalArgumentException.class, () -> as("admin", "ROLE_ADMIN", () -> rules.list(-1, 10)));
        assertThrows(IllegalArgumentException.class, () -> as("admin", "ROLE_ADMIN", () -> rules.list(0, 101)));

        var json = JsonMapper.builder().build();
        var events = jdbc.queryForList("SELECT payload::text FROM outbox_events WHERE routing_key='rules.changed' ORDER BY id", String.class);
        var initial = json.readTree(events.getFirst());
        assertTrue(initial.path("payload").path("old_thresholds").isNull());
        var changed = json.readTree(events.getLast());
        assertEquals("rules.changed", changed.path("type").asString());
        assertEquals(1, changed.path("schema_version").asInt());
        assertEquals(2, changed.path("payload").path("version").asInt());
        assertEquals("admin", changed.path("payload").path("author").asString());
        assertEquals(0.8, changed.path("payload").path("old_thresholds").path("probability_threshold").asDouble());
        assertEquals(0.2, changed.path("payload").path("new_thresholds").path("uncertainty_threshold").asDouble());
        assertEquals(second.createdAt(), java.time.Instant.parse(changed.path("occurred_at").asString()));
        assertTrue(changed.path("trace_id").asString().matches("[A-Za-z0-9_-]{1,64}"));
        assertEquals(2, events());
    }

    @Test
    void concurrentInitializationSerializesVersionsAndIdenticalRetriesDoNotEmitEvents() throws Exception {
        var start = new CountDownLatch(2);
        DecisionRule left;
        DecisionRule right;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(change(start, "admin-a", new RuleThresholds(0.0, 1.0)));
            var b = workers.submit(change(start, "admin-b", new RuleThresholds(1.0, 0.0)));
            left = a.get(10, TimeUnit.SECONDS);
            right = b.get(10, TimeUnit.SECONDS);
        }
        assertNotEquals(left.version(), right.version());
        assertEquals(List.of(1, 2), jdbc.queryForList("SELECT version FROM decision_rules ORDER BY version", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM decision_rules WHERE active", Integer.class));
        var current = left.version() == 2 ? left : right;
        var previous = left.version() == 1 ? left : right;
        assertEquals(current, as("reader", "ROLE_ANALYST", () -> rules.list(0, 10)).active());
        var event = JsonMapper.builder().build().readTree(jdbc.queryForObject(
            "SELECT payload::text FROM outbox_events WHERE routing_key='rules.changed' AND (payload->'payload'->>'version')::int=2", String.class));
        assertEquals(current.createdBy(), event.path("payload").path("author").asString());
        assertEquals(previous.probabilityThreshold(), event.path("payload").path("old_thresholds").path("probability_threshold").asDouble());

        var retries = new CountDownLatch(2);
        var thresholds = new RuleThresholds(current.probabilityThreshold(), current.uncertaintyThreshold());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(change(retries, "admin-a", thresholds));
            var b = workers.submit(change(retries, "admin-b", thresholds));
            assertEquals(current, a.get(10, TimeUnit.SECONDS));
            assertEquals(current, b.get(10, TimeUnit.SECONDS));
        }
        assertEquals(2, events());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM decision_rules", Integer.class));
    }

    private Callable<DecisionRule> change(CountDownLatch start, String author, RuleThresholds thresholds) {
        return () -> {
            start.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            return as(author, "ROLE_ADMIN", () -> rules.update(thresholds, "trace"));
        };
    }

    private DecisionRule update(RuleThresholds thresholds) {
        return as("admin", "ROLE_ADMIN", () -> rules.update(thresholds, "invalid\ntrace"));
    }

    private int events() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE routing_key='rules.changed'", Integer.class);
    }

    private void rejectEvents() {
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT fail_rules_change CHECK (routing_key <> 'rules.changed') NOT VALID");
    }

    private void allowEvents() {
        jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT fail_rules_change");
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
}
