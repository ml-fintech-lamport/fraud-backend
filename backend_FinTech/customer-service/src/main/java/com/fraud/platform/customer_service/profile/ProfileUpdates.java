package com.fraud.platform.customer_service.profile;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ProfileUpdates {
    private final JdbcTemplate db;
    private final int medium;
    private final int high;

    public ProfileUpdates(JdbcTemplate db, @Value("${customer.profile.medium-threshold}") int medium,
            @Value("${customer.profile.high-threshold}") int high) {
        if (medium < 1 || high <= medium) throw new IllegalArgumentException("Expected 0 < medium < high alert counts");
        this.db = db;
        this.medium = medium;
        this.high = high;
    }

    @Transactional
    public void apply(EvaluatedTransaction event) {
        int inserted = db.update("""
            INSERT INTO processed_evaluations (event_id, transaction_id, customer_id, decision)
            VALUES (?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING
            """, event.eventId(), event.transactionId(), event.customerId(), event.decision().name());
        if (inserted == 0) {
            Boolean same = db.queryForObject("""
                SELECT transaction_id = ? AND customer_id = ? AND decision = ?
                FROM processed_evaluations WHERE event_id = ?
                """, Boolean.class, event.transactionId(), event.customerId(), event.decision().name(), event.eventId());
            if (!Boolean.TRUE.equals(same)) throw new AmqpRejectAndDontRequeueException("Conflicting event ID");
            return;
        }
        int alert = event.decision() == EvaluatedTransaction.Decision.APPROVE ? 0 : 1;
        // Concurrent deliveries serialize on the profile row. Reconfigured thresholds never lower an existing level.
        int changed = db.update("""
            UPDATE risk_profiles SET transaction_count = transaction_count + 1, alert_count = alert_count + ?,
                risk_level = CASE WHEN risk_level = 'HIGH' OR alert_count + ? >= ? THEN 'HIGH'
                                  WHEN risk_level = 'MEDIUM' OR alert_count + ? >= ? THEN 'MEDIUM'
                                  ELSE 'LOW' END, updated_at = clock_timestamp()
            WHERE customer_id = ?
            """, alert, alert, high, alert, medium, event.customerId());
        if (changed == 0) throw new AmqpRejectAndDontRequeueException("Customer profile does not exist");
    }
}
