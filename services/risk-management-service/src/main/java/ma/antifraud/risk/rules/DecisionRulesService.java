package ma.antifraud.risk.rules;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ma.antifraud.outbox.OutboxEvent;
import ma.antifraud.outbox.OutboxWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DecisionRulesService {
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final int maxPageSize;

    public DecisionRulesService(JdbcTemplate jdbc, OutboxWriter outbox,
            @Value("${risk.rules.max-page-size}") int maxPageSize) {
        if (maxPageSize < 1) throw new IllegalArgumentException("Positive rules page limit required");
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.maxPageSize = maxPageSize;
    }

    @PreAuthorize("hasAnyRole('ANALYST', 'ADMIN')")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public DecisionRulesPage list(int page, int size) {
        if (page < 0 || size < 1 || size > maxPageSize) throw new IllegalArgumentException("Invalid rules pagination");
        var active = active();
        long count = jdbc.queryForObject("SELECT count(*) FROM decision_rules", Long.class);
        var history = jdbc.query("SELECT * FROM decision_rules ORDER BY version DESC LIMIT ? OFFSET ?",
            (rs, row) -> rule(rs), size, (long) page * size);
        return new DecisionRulesPage(active, history, page, size, count, count / size + (count % size == 0 ? 0 : 1));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 5)
    public DecisionRule update(RuleThresholds thresholds, String incomingTraceId) {
        Objects.requireNonNull(thresholds, "Thresholds are required");
        String author = SecurityContextHolder.getContext().getAuthentication().getName();
        // JWT integration must map the verified sub to Authentication.name, never a request field.
        if (author == null || author.isBlank() || author.length() > 100
                || author.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException("Invalid rule author");
        }

        // A row lock cannot protect the first version in an empty table. This brief write lock
        // serializes rule administrators (including initialization) without blocking assessment reads.
        jdbc.execute("LOCK TABLE decision_rules IN SHARE ROW EXCLUSIVE MODE");
        var previous = active();
        if (previous != null && previous.probabilityThreshold() == thresholds.probabilityThreshold()
                && previous.uncertaintyThreshold() == thresholds.uncertaintyThreshold()) return previous;

        int version = Math.incrementExact(jdbc.queryForObject("SELECT COALESCE(max(version), 0) FROM decision_rules", Integer.class));
        jdbc.update("UPDATE decision_rules SET active = false WHERE active");
        var created = jdbc.queryForObject("""
            INSERT INTO decision_rules (version, probability_threshold, uncertainty_threshold, active, created_by, created_at)
            VALUES (?, ?, ?, true, ?, clock_timestamp()) RETURNING *
            """, (rs, row) -> rule(rs), version, thresholds.probabilityThreshold(), thresholds.uncertaintyThreshold(), author);

        var payload = new LinkedHashMap<String, Object>();
        payload.put("version", created.version());
        payload.put("author", author);
        payload.put("old_thresholds", previous == null ? null : thresholds(previous));
        payload.put("new_thresholds", thresholds(created));
        String traceId = incomingTraceId != null && incomingTraceId.matches("[A-Za-z0-9_-]{1,64}")
            ? incomingTraceId : UUID.randomUUID().toString();
        // Provisional C05 payload; shared publication remains disabled until the contract is agreed.
        outbox.write(new OutboxEvent(UUID.randomUUID(), "rules.changed", "rules.changed", 1,
            created.createdAt(), traceId, payload));
        return created;
    }

    private DecisionRule active() {
        return jdbc.query("SELECT * FROM decision_rules WHERE active", (rs, row) -> rule(rs)).stream().findFirst().orElse(null);
    }

    private static Map<String, Double> thresholds(DecisionRule rule) {
        return Map.of("probability_threshold", rule.probabilityThreshold(), "uncertainty_threshold", rule.uncertaintyThreshold());
    }

    private static DecisionRule rule(ResultSet rs) throws SQLException {
        return new DecisionRule(rs.getInt("version"), rs.getDouble("probability_threshold"),
            rs.getDouble("uncertainty_threshold"), rs.getBoolean("active"), rs.getString("created_by"),
            rs.getTimestamp("created_at").toInstant());
    }
}
