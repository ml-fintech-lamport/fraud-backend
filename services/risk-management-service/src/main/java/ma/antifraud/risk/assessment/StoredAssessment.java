package ma.antifraud.risk.assessment;

import java.time.Instant;
import ma.antifraud.risk.domain.DecisionEngine.Decision;
import ma.antifraud.risk.domain.DecisionEngine.Reason;

public record StoredAssessment(
        String transactionId, String customerId, Decision decision, Reason reason,
        Double probability, Double uncertainty, String modelVersion, Long inferenceMs,
        int rulesVersion, double probabilityThreshold, double uncertaintyThreshold,
        Long caseId, Instant decidedAt) {}
