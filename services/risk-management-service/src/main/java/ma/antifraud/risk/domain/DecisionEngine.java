package ma.antifraud.risk.domain;

import java.util.Objects;
import java.util.Optional;

/** Pure business rule: uncertainty is evaluated before fraud probability. */
public final class DecisionEngine {
    public enum Decision { APPROVE, BLOCK, REVIEW }
    public enum Reason { LOW_RISK, HIGH_PROBABILITY, HIGH_UNCERTAINTY, FALLBACK }
    public record Outcome(Decision decision, Reason reason) {}

    public record Rules(int version, double probabilityThreshold, double uncertaintyThreshold) {
        public Rules {
            if (version < 1) throw new IllegalArgumentException("Rules version must be positive");
            score(probabilityThreshold);
            score(uncertaintyThreshold);
        }
    }

    public record Prediction(double probability, double uncertainty, String modelVersion, long inferenceMs) {
        public Prediction {
            score(probability);
            score(uncertainty);
            if (modelVersion == null || modelVersion.isBlank()) {
                throw new IllegalArgumentException("Model version is required");
            }
            if (inferenceMs < 0) throw new IllegalArgumentException("Inference duration cannot be negative");
        }
    }

    public Outcome decide(Optional<Prediction> prediction, Rules rules) {
        Objects.requireNonNull(prediction);
        Objects.requireNonNull(rules);
        if (prediction.isEmpty()) return new Outcome(Decision.REVIEW, Reason.FALLBACK);
        var result = prediction.get();
        if (result.uncertainty() > rules.uncertaintyThreshold()) {
            return new Outcome(Decision.REVIEW, Reason.HIGH_UNCERTAINTY);
        }
        if (result.probability() >= rules.probabilityThreshold()) {
            return new Outcome(Decision.BLOCK, Reason.HIGH_PROBABILITY);
        }
        return new Outcome(Decision.APPROVE, Reason.LOW_RISK);
    }

    private static void score(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("Scores and thresholds must be finite and between 0 and 1");
        }
    }
}
