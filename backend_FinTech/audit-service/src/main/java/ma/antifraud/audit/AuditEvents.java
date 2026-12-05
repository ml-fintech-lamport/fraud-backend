package ma.antifraud.audit;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import ma.antifraud.consumers.EventDelivery;
import ma.antifraud.consumers.EventEnvelope;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static ma.antifraud.consumers.EventEnvelope.*;

@Component
public class AuditEvents {
    enum Action { TRANSACTION_EVALUATED, REVIEW_COMPLETED, RULES_CHANGED, USER_CREATED, USER_STATUS_CHANGED,
        USER_LOCKED, CUSTOMER_CREATED, CUSTOMER_UPDATED }

    private final EventDelivery delivery;
    private final JdbcTemplate db;
    private final JsonMapper json;
    public AuditEvents(EventDelivery delivery, JdbcTemplate db, JsonMapper json) {
        this.delivery = delivery; this.db = db; this.json = json;
    }

    @RabbitListener(queues = "audit.q", ackMode = "AUTO")
    public void receive(Message message) { delivery.receive(message, this::append); }

    void append(EventEnvelope e) {
        var p = e.payload();
        var details = new LinkedHashMap<String, Object>();
        String actor, tx = null;
        boolean service = false;
        Action action;
        switch (e.type()) {
            case "transaction.evaluated" -> {
                action = Action.TRANSACTION_EVALUATED; service = true; actor = "risk-management-service"; tx = e.transactionId();
                details.put("decision", e.choice("decision", "BLOCK", "REVIEW", "APPROVE"));
                String reason = e.choice("reason", "LOW_RISK", "HIGH_PROBABILITY", "HIGH_UNCERTAINTY", "FALLBACK");
                details.put("reason", reason);
                boolean fallback = reason.equals("FALLBACK");
                details.put("fraud_probability", score(p, "probability", fallback));
                details.put("uncertainty", score(p, "uncertainty", fallback));
                if (fallback && p.path("model_version").isNull()) details.put("model_version", null);
                else {
                    var version = text(p, "model_version");
                    if (version.length() > 200 || version.contains("@") || version.codePoints().anyMatch(Character::isISOControl)) throw invalid();
                    details.put("model_version", version);
                }
                details.put("rules_version", e.positive("rules_version"));
            }
            case "review.completed" -> {
                action = Action.REVIEW_COMPLETED; actor = actor(p, "analyst_id"); tx = e.transactionId();
                details.put("case_id", e.positive("case_id"));
                details.put("final_decision", e.choice("final_decision", "APPROVED", "REJECTED"));
                // Only the producer's approved non-personal comment codes enter the journal.
                String comment = text(p, "comment");
                if (comment.matches("[A-Z][A-Z0-9_]{0,99}")) details.put("comment", comment);
            }
            case "rules.changed" -> {
                action = Action.RULES_CHANGED; actor = actor(p, "author");
                details.put("version", e.positive("version"));
                details.put("old_thresholds", p.path("old_thresholds").isNull() ? null : thresholds(p.path("old_thresholds")));
                details.put("new_thresholds", thresholds(p.path("new_thresholds")));
            }
            case "user.created" -> {
                action = Action.USER_CREATED; actor = actor(p, "created_by");
                details.put("user_id", e.positive("user_id"));
                details.put("role", e.choice("role", "ANALYST", "ADMIN", "SYSTEM", "SERVICE"));
            }
            case "user.status_changed" -> {
                action = Action.USER_STATUS_CHANGED; actor = actor(p, "changed_by");
                details.put("user_id", e.positive("user_id"));
                for (String key : new String[]{"old_active", "new_active"}) {
                    if (!p.path(key).isBoolean()) throw invalid();
                    details.put(key, p.path(key).booleanValue());
                }
            }
            case "user.locked" -> {
                action = Action.USER_LOCKED; actor = "auth-service"; service = true;
                details.put("user_id", e.positive("user_id"));
                details.put("failed_attempts", e.positive("failed_attempts"));
            }
            case "customer.created", "customer.updated" -> {
                boolean created = e.type().equals("customer.created");
                action = created ? Action.CUSTOMER_CREATED : Action.CUSTOMER_UPDATED;
                actor = actor(p, created ? "created_by" : "updated_by");
                var customer = text(p, "customer_id");
                if (!customer.matches("C-[0-9]{1,10}")) throw invalid();
                details.put("customer_id", customer);
                if (!created) {
                    var fields = p.path("changed_fields");
                    if (!fields.isArray() || fields.isEmpty()) throw invalid();
                    var changes = new ArrayList<String>();
                    for (JsonNode field : fields) {
                        if (!field.isString() || !Set.of("full_name", "country", "segment", "status").contains(field.stringValue())) throw invalid();
                        changes.add(field.stringValue());
                    }
                    details.put("changed_fields", changes);
                }
            }
            default -> throw invalid();
        }
        db.update("""
            INSERT INTO audit_log(event_id,occurred_at,actor_type,actor,action,transaction_id,details_json)
            VALUES (?, ?, ?, ?, ?, ?, ?::jsonb) ON CONFLICT (event_id) DO NOTHING
            """, e.id(), Timestamp.from(e.occurredAt()), service || actor.equals("system") ? "SERVICE" : "USER",
            actor, action.name(), tx, json.writeValueAsString(details));
    }

    private static String actor(JsonNode payload, String key) {
        String value = text(payload, key);
        if (!value.matches("[0-9]{1,19}|system|legacy-actor|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) throw invalid();
        return value;
    }
    private static Double score(JsonNode p, String name, boolean nullable) {
        var n = p.path(name);
        if (nullable && n.isNull()) return null;
        if (!n.isNumber() || !Double.isFinite(n.doubleValue()) || n.doubleValue() < 0 || n.doubleValue() > 1) throw invalid();
        return n.doubleValue();
    }
    private static Map<String, Double> thresholds(JsonNode p) {
        return Map.of("probability_threshold", score(p, "probability_threshold", false),
            "uncertainty_threshold", score(p, "uncertainty_threshold", false));
    }
}
