package ma.antifraud.transaction.review;

import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReviewCompletionService {
    private final JdbcTemplate jdbc;

    public ReviewCompletionService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Returning through the transaction proxy means both the business write and marker have committed. */
    @Transactional(timeout = 5)
    public void accept(ReviewCompleted event) {
        String fingerprint = event.fingerprint();
        int inserted = jdbc.update("""
            INSERT INTO processed_events (event_id, review_fingerprint) VALUES (?, ?) ON CONFLICT DO NOTHING
            """, event.eventId(), fingerprint);
        if (inserted == 0) {
            String existing = jdbc.queryForObject("SELECT review_fingerprint FROM processed_events WHERE event_id = ?",
                String.class, event.eventId());
            if (!fingerprint.equals(existing)) throw new InvalidReviewEventException("Conflicting event ID");
            return;
        }
        // Evaluation completion takes this same lock before checking transaction_reviews.
        var states = jdbc.queryForList("SELECT status FROM transactions WHERE transaction_id = ? FOR UPDATE",
            String.class, event.transactionId());
        if (states.isEmpty()) throw new InvalidReviewEventException("Review has no admitted transaction");
        String state = states.getFirst();
        if ("EVALUATED".equals(state)) throw new InvalidReviewEventException("Transaction did not require review");
        var existing = jdbc.queryForList("SELECT case_id, final_decision FROM transaction_reviews WHERE transaction_id = ?",
            event.transactionId());
        if (!existing.isEmpty()) {
            var row = existing.getFirst();
            if (((Number) row.get("case_id")).longValue() != event.caseId()
                    || !event.finalDecision().equals(row.get("final_decision"))) {
                throw new InvalidReviewEventException("Conflicting review completion");
            }
        } else {
            if ("FINALIZED".equals(state)) throw new InvalidReviewEventException("Missing finalized review record");
            // Reject case reuse explicitly; a concurrent unique-key violation is retried and classified on redelivery.
            if (jdbc.queryForObject("SELECT count(*) FROM transaction_reviews WHERE case_id = ?", Long.class, event.caseId()) != 0) {
                throw new InvalidReviewEventException("Review case belongs to another transaction");
            }
            jdbc.update("""
                INSERT INTO transaction_reviews (transaction_id, case_id, final_decision, reviewed_at, event_id)
                VALUES (?, ?, ?, ?, ?)
                """, event.transactionId(), event.caseId(), event.finalDecision(), Timestamp.from(event.occurredAt()), event.eventId());
        }
        jdbc.update("UPDATE transactions SET status = 'FINALIZED' WHERE transaction_id = ? AND status = 'PENDING_REVIEW'",
            event.transactionId());
    }
}
