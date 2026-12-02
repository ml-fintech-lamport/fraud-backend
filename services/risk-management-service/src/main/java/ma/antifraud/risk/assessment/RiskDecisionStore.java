package ma.antifraud.risk.assessment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import ma.antifraud.outbox.OutboxEvent;
import ma.antifraud.outbox.OutboxWriter;
import ma.antifraud.risk.domain.DecisionEngine.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Risk-owned business persistence using the reusable transactional outbox writer. */
@Repository
public class RiskDecisionStore {
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final TransactionTemplate writes;

    public RiskDecisionStore(JdbcTemplate jdbc, OutboxWriter outbox, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.writes = new TransactionTemplate(transactions);
        writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // The loser of INSERT ON CONFLICT must see the winner in the subsequent SELECT.
        writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        writes.setTimeout(5);
    }

    public Optional<StoredAssessment> find(String transactionId) {
        return jdbc.query("""
            SELECT d.*, c.id AS case_id FROM risk_decisions d
            LEFT JOIN review_cases c ON c.transaction_id = d.transaction_id
            WHERE d.transaction_id = ?
            """, (rs, row) -> assessment(rs), transactionId).stream().findFirst();
    }

    public Rules activeRules() {
        return jdbc.query("""
            SELECT version, probability_threshold, uncertainty_threshold FROM decision_rules WHERE active
            """, (rs, row) -> new Rules(rs.getInt("version"), rs.getDouble("probability_threshold"),
                rs.getDouble("uncertainty_threshold"))).stream().findFirst()
            .orElseThrow(RulesUnavailableException::new);
    }

    StoredAssessment save(AssessmentRequest request, Rules rules, Optional<Prediction> prediction,
            Outcome outcome, String traceId) {
        return writes.execute(status -> {
            Prediction p = prediction.orElse(null);
            var inserted = jdbc.query("""
                INSERT INTO risk_decisions (transaction_id, customer_id, decision, reason,
                    fraud_probability, uncertainty, model_version, inference_ms, rules_version,
                    probability_threshold, uncertainty_threshold)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (transaction_id) DO NOTHING RETURNING id
                """, (rs, row) -> rs.getLong(1), request.transactionId(), request.customerId(),
                outcome.decision().name(), outcome.reason().name(), p == null ? null : p.probability(),
                p == null ? null : p.uncertainty(), p == null ? null : p.modelVersion(),
                p == null ? null : p.inferenceMs(), rules.version(), rules.probabilityThreshold(), rules.uncertaintyThreshold());
            if (inserted.isEmpty()) return find(request.transactionId()).orElseThrow();

            if (outcome.decision() == Decision.REVIEW) {
                jdbc.update("INSERT INTO review_cases (transaction_id) VALUES (?)", request.transactionId());
            }
            var result = find(request.transactionId()).orElseThrow();
            var evaluated = new LinkedHashMap<String, Object>();
            evaluated.put("transaction_id", result.transactionId());
            evaluated.put("customer_id", result.customerId());
            evaluated.put("decision", result.decision().name());
            evaluated.put("reason", result.reason().name());
            evaluated.put("probability", result.probability());
            evaluated.put("uncertainty", result.uncertainty());
            evaluated.put("model_version", result.modelVersion());
            evaluated.put("rules_version", result.rulesVersion());
            writeEvent("transaction.evaluated", result, traceId, evaluated);
            if (result.decision() == Decision.BLOCK) {
                writeEvent("transaction.blocked", result, traceId,
                    Map.of("transaction_id", result.transactionId(), "reason", result.reason().name()));
            } else if (result.decision() == Decision.REVIEW) {
                writeEvent("transaction.review", result, traceId,
                    Map.of("transaction_id", result.transactionId(), "case_id", result.caseId(), "reason", result.reason().name()));
            }
            return result;
        });
    }

    private void writeEvent(String routingKey, StoredAssessment result, String traceId, Map<String, Object> payload) {
        // Provisional C05 contract: type equals routing key; schema_version is integer 1.
        outbox.write(new OutboxEvent(UUID.randomUUID(), routingKey, routingKey, 1, result.decidedAt(), traceId, payload));
    }

    private static StoredAssessment assessment(ResultSet rs) throws SQLException {
        return new StoredAssessment(rs.getString("transaction_id"), rs.getString("customer_id"),
            Decision.valueOf(rs.getString("decision")), Reason.valueOf(rs.getString("reason")),
            rs.getObject("fraud_probability", Double.class), rs.getObject("uncertainty", Double.class),
            rs.getString("model_version"), rs.getObject("inference_ms", Long.class), rs.getInt("rules_version"),
            rs.getDouble("probability_threshold"), rs.getDouble("uncertainty_threshold"),
            rs.getObject("case_id", Long.class), rs.getTimestamp("decided_at").toInstant());
    }
}
