package ma.antifraud.transaction.evaluation;

/** Transaction-owned boundary implemented by the authenticated internal risk HTTP client. */
@FunctionalInterface
public interface RiskAssessor {
    DecisionResponse assess(EvaluationRequest request, String traceId);
}
