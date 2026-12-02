package ma.antifraud.transaction.evaluation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import static ma.antifraud.transaction.evaluation.EvaluationException.Code.*;

@Repository
public class TransactionStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final RequestFingerprint fingerprint;
    private final TransactionTemplate writes;

    public TransactionStore(JdbcTemplate jdbc, JsonMapper json, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.json = json;
        this.fingerprint = new RequestFingerprint(json);
        writes = new TransactionTemplate(transactions);
        writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        writes.setTimeout(5);
    }

    record Submission(String key, String transactionId, String hash, DecisionResponse response, UUID token) {}
    record Claim(UUID token, DecisionResponse response) {}

    String fingerprint(EvaluationRequest request) { return fingerprint.hash(request); }

    Optional<Submission> lookup(String key, String transactionId, String hash) {
        var rows = jdbc.query("SELECT * FROM idempotency_keys WHERE idempotency_key = ? OR transaction_id = ?",
            (rs, row) -> submission(rs), key, transactionId);
        rows.forEach(row -> requireMatching(row, key, transactionId, hash));
        return rows.stream().findFirst();
    }

    Claim acquire(String key, EvaluationRequest request, String hash, Duration lease) {
        return writes.execute(status -> {
            jdbc.update("""
                INSERT INTO transactions (transaction_id, customer_id, amount, currency, occurred_at, features, status)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, 'RECEIVED') ON CONFLICT (transaction_id) DO NOTHING
                """, request.transactionId(), request.customerId(), request.amount(), request.currency(),
                Timestamp.from(request.timestamp()), json.writeValueAsString(request.features()));
            jdbc.update("""
                INSERT INTO idempotency_keys (idempotency_key, transaction_id, request_hash)
                VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                """, key, request.transactionId(), hash);
            var stored = locked(key).orElseThrow(() -> new EvaluationException(CONFLICT));
            requireMatching(stored, key, request.transactionId(), hash);
            if (stored.response() != null) return new Claim(null, stored.response());
            UUID token = UUID.randomUUID();
            int updated = jdbc.update("""
                UPDATE idempotency_keys SET evaluation_token = ?,
                    evaluation_lease_until = clock_timestamp() + (? * interval '1 millisecond')
                WHERE idempotency_key = ? AND (evaluation_token IS NULL OR evaluation_lease_until <= clock_timestamp())
                """, token, lease.toMillis(), key);
            if (updated != 1) throw new EvaluationException(IN_PROGRESS);
            return new Claim(token, null);
        });
    }

    DecisionResponse complete(String key, String transactionId, UUID token, DecisionResponse response) {
        return writes.execute(status -> {
            var stored = locked(key).orElseThrow();
            if (stored.response() != null) return stored.response();
            if (!token.equals(stored.token()) || !transactionId.equals(stored.transactionId())) {
                throw new EvaluationException(IN_PROGRESS);
            }
            // Serialize with review delivery before reading the durable early completion.
            jdbc.queryForObject("SELECT status FROM transactions WHERE transaction_id = ? FOR UPDATE", String.class, transactionId);
            boolean reviewed = jdbc.queryForObject("SELECT count(*) FROM transaction_reviews WHERE transaction_id = ?",
                Long.class, transactionId) != 0;
            if (reviewed && response.decision() != DecisionResponse.Decision.REVIEW) {
                throw new IllegalStateException("Review completion conflicts with risk assessment");
            }
            String nextState = reviewed ? "FINALIZED" : response.transactionStatus();
            if (jdbc.update("UPDATE transactions SET status = ? WHERE transaction_id = ? AND status = 'RECEIVED'",
                    nextState, transactionId) != 1) {
                throw new IllegalStateException("Unexpected transaction state during completion");
            }
            jdbc.update("""
                UPDATE idempotency_keys SET response_json = ?::jsonb, evaluation_token = NULL, evaluation_lease_until = NULL
                WHERE idempotency_key = ?
                """, json.writeValueAsString(response), key);
            return response;
        });
    }

    void release(String key, UUID token) {
        writes.executeWithoutResult(status -> jdbc.update("""
            UPDATE idempotency_keys SET evaluation_token = NULL, evaluation_lease_until = NULL
            WHERE idempotency_key = ? AND evaluation_token = ? AND response_json IS NULL
            """, key, token));
    }

    private Optional<Submission> locked(String key) {
        return jdbc.query("SELECT * FROM idempotency_keys WHERE idempotency_key = ? FOR UPDATE",
            (rs, row) -> submission(rs), key).stream().findFirst();
    }

    private Submission submission(ResultSet rs) throws SQLException {
        String response = rs.getString("response_json");
        return new Submission(rs.getString("idempotency_key"), rs.getString("transaction_id"), rs.getString("request_hash"),
            response == null ? null : json.readValue(response, DecisionResponse.class), rs.getObject("evaluation_token", UUID.class));
    }

    private static void requireMatching(Submission stored, String key, String transactionId, String hash) {
        if (!stored.key().equals(key) || !stored.transactionId().equals(transactionId) || !stored.hash().equals(hash)) {
            throw new EvaluationException(CONFLICT);
        }
    }
}
