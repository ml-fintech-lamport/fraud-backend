package ma.antifraud.risk;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Persisted shared-database counts; replicas of the same service see the same values. */
@Component
class RiskMetrics {
    RiskMetrics(MeterRegistry registry, JdbcTemplate jdbc) {
        for (String decision : new String[]{"APPROVE", "BLOCK", "REVIEW"}) {
            Gauge.builder("risk.decisions.stored", jdbc,
                    db -> db.queryForObject("SELECT count(*) FROM risk_decisions WHERE decision=?", Long.class, decision))
                .tag("decision", decision).description("Persisted decisions by outcome").register(registry);
        }
        Gauge.builder("risk.reviews.open", jdbc,
                db -> db.queryForObject("SELECT count(*) FROM review_cases WHERE status='OPEN'", Long.class))
            .description("Currently open review cases").register(registry);
    }
}
