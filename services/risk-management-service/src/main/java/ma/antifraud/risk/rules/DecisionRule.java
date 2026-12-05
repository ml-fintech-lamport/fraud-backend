package ma.antifraud.risk.rules;

import java.time.Instant;

/** Thresholds and authorship are retained; only the active marker changes on replacement. */
public record DecisionRule(int version, double probabilityThreshold, double uncertaintyThreshold,
        boolean active, String createdBy, Instant createdAt) {}
