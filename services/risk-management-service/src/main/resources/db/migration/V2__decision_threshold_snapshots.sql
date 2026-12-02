-- Preserve the actual thresholds even if administrative rule management changes later.
ALTER TABLE risk_decisions ADD COLUMN probability_threshold DOUBLE PRECISION;
ALTER TABLE risk_decisions ADD COLUMN uncertainty_threshold DOUBLE PRECISION;

UPDATE risk_decisions d
SET probability_threshold = r.probability_threshold,
    uncertainty_threshold = r.uncertainty_threshold
FROM decision_rules r WHERE r.version = d.rules_version;

ALTER TABLE risk_decisions
    ALTER COLUMN probability_threshold SET NOT NULL,
    ALTER COLUMN uncertainty_threshold SET NOT NULL,
    ADD CONSTRAINT decision_probability_threshold_range CHECK (probability_threshold BETWEEN 0 AND 1),
    ADD CONSTRAINT decision_uncertainty_threshold_range CHECK (uncertainty_threshold BETWEEN 0 AND 1);
