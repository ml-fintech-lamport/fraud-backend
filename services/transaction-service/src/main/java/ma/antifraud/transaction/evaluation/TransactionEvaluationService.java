package ma.antifraud.transaction.evaluation;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static ma.antifraud.transaction.evaluation.EvaluationException.Code.*;

/** Application orchestration; HTTP adapters are wired separately in EvaluationConfiguration. */
public final class TransactionEvaluationService {
    private final TransactionStore store;
    private final CustomerLookup customers;
    private final RiskAssessor risk;
    private final Duration lease;

    public TransactionEvaluationService(TransactionStore store, CustomerLookup customers, RiskAssessor risk, Duration lease) {
        this.store = Objects.requireNonNull(store);
        this.customers = Objects.requireNonNull(customers);
        this.risk = Objects.requireNonNull(risk);
        if (lease == null || lease.isNegative() || lease.toMillis() < 1) {
            throw new IllegalArgumentException("Evaluation lease must be positive");
        }
        this.lease = lease;
    }

    public DecisionResponse evaluate(String idempotencyKey, EvaluationRequest request, String incomingTraceId) {
        // Never permit a caller's transaction to hold a DB connection across network calls.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Evaluation must run outside a database transaction");
        }
        EvaluationRequest.identifier(idempotencyKey, 200, "idempotencyKey");
        Objects.requireNonNull(request);
        String hash = store.fingerprint(request);
        var existing = store.lookup(idempotencyKey, request.transactionId(), hash);
        if (existing.isPresent() && existing.get().response() != null) return existing.get().response();
        String traceId = incomingTraceId != null && incomingTraceId.matches("[A-Za-z0-9_-]{1,64}")
            ? incomingTraceId : UUID.randomUUID().toString();
        if (existing.isEmpty()) {
            var customer = customers.lookup(request.customerId(), traceId);
            if (customer == CustomerLookup.Result.NOT_FOUND) throw new EvaluationException(CUSTOMER_NOT_FOUND);
            if (customer != CustomerLookup.Result.FOUND) throw new EvaluationException(CUSTOMER_UNAVAILABLE);
        }
        var claim = store.acquire(idempotencyKey, request, hash, lease);
        if (claim.response() != null) return claim.response();
        return assessAndComplete(idempotencyKey, request, claim.token(), traceId);
    }

    void recoverOne(Duration retryDelay) {
        store.claimForRecovery(lease, retryDelay).ifPresent(item ->
            assessAndComplete(item.key(), item.request(), item.token(), UUID.randomUUID().toString()));
    }

    private DecisionResponse assessAndComplete(String idempotencyKey, EvaluationRequest request, UUID token, String traceId) {
        try {
            var response = risk.assess(request, traceId);
            if (response == null || !request.transactionId().equals(response.transactionId())) {
                throw new EvaluationException(INVALID_RISK_RESPONSE);
            }
            return store.complete(idempotencyKey, request.transactionId(), token, response);
        } catch (RuntimeException ex) {
            try {
                store.release(idempotencyKey, token);
            } catch (RuntimeException releaseFailure) {
                // Preserve the actual failure. If the DB is down, lease expiry permits recovery.
                ex.addSuppressed(releaseFailure);
            }
            throw ex;
        }
    }
}
