package ma.antifraud.transaction.evaluation;

/** Transaction-owned boundary value, independent of the risk service's Java module. */
public record DecisionResponse(String transactionId, Decision decision, Double fraudProbability,
        Double uncertainty, String modelVersion, Reason reason) {
    public enum Decision { APPROVE, BLOCK, REVIEW }
    public enum Reason { LOW_RISK, HIGH_PROBABILITY, HIGH_UNCERTAINTY, FALLBACK }

    public DecisionResponse {
        EvaluationRequest.identifier(transactionId, 100, "transactionId");
        if (decision == null || reason == null) throw new IllegalArgumentException("Decision and reason are required");
        boolean compatible = switch (decision) {
            case APPROVE -> reason == Reason.LOW_RISK;
            case BLOCK -> reason == Reason.HIGH_PROBABILITY;
            case REVIEW -> reason == Reason.HIGH_UNCERTAINTY || reason == Reason.FALLBACK;
        };
        if (!compatible) throw new IllegalArgumentException("Inconsistent decision and reason");
        if (reason == Reason.FALLBACK) {
            if (fraudProbability != null || uncertainty != null || modelVersion != null) {
                throw new IllegalArgumentException("Fallback must preserve missing scores/model as null");
            }
        } else {
            score(fraudProbability);
            score(uncertainty);
            if (modelVersion == null || modelVersion.isBlank()) throw new IllegalArgumentException("Model version is required");
        }
    }

    String transactionStatus() {
        return decision == Decision.REVIEW ? "PENDING_REVIEW" : "EVALUATED";
    }

    private static void score(Double value) {
        if (value == null || !Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("Scores must be finite and between 0 and 1");
        }
    }
}
