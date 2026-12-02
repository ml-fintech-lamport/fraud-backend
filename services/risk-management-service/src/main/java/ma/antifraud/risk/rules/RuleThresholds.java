package ma.antifraud.risk.rules;

import ma.antifraud.risk.domain.DecisionEngine.Rules;

public record RuleThresholds(Double probabilityThreshold, Double uncertaintyThreshold) {
    public RuleThresholds {
        if (probabilityThreshold == null || uncertaintyThreshold == null) {
            throw new IllegalArgumentException("Both thresholds are required");
        }
        // Use the same score domain as assessment, including finite-value validation.
        new Rules(1, probabilityThreshold, uncertaintyThreshold);
    }
}
