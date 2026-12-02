package ma.antifraud.risk.assessment;

import java.util.UUID;
import ma.antifraud.risk.domain.DecisionEngine;
import ma.antifraud.risk.ml.MlClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiskAssessmentService {
    private final RiskDecisionStore store;
    private final MlClient ml;
    private final DecisionEngine engine = new DecisionEngine();

    public RiskAssessmentService(RiskDecisionStore store, MlClient ml) {
        this.store = store;
        this.ml = ml;
    }

    // Do not hold a database transaction/connection while waiting for inference.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public StoredAssessment assess(AssessmentRequest request, String incomingTraceId) {
        var existing = store.find(request.transactionId());
        if (existing.isPresent()) return existing.get();
        var rules = store.activeRules();
        var traceId = incomingTraceId != null && incomingTraceId.matches("[A-Za-z0-9_-]{1,64}")
            ? incomingTraceId : UUID.randomUUID().toString();
        var prediction = ml.predict(request, traceId);
        return store.save(request, rules, prediction, engine.decide(prediction, rules), traceId);
    }
}
