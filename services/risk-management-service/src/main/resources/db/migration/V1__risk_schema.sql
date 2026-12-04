CREATE TABLE decision_rules (
    id BIGSERIAL PRIMARY KEY,
    version INTEGER NOT NULL UNIQUE CHECK (version > 0),
    probability_threshold DOUBLE PRECISION NOT NULL CHECK (probability_threshold BETWEEN 0 AND 1),
    uncertainty_threshold DOUBLE PRECISION NOT NULL CHECK (uncertainty_threshold BETWEEN 0 AND 1),
    active BOOLEAN NOT NULL DEFAULT false,
    created_by VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX one_active_rules_version ON decision_rules (active) WHERE active;

CREATE TABLE risk_decisions (
    id BIGSERIAL PRIMARY KEY,
    transaction_id VARCHAR(100) NOT NULL UNIQUE,
    customer_id VARCHAR(30) NOT NULL,
    decision VARCHAR(10) NOT NULL CHECK (decision IN ('APPROVE', 'BLOCK', 'REVIEW')),
    fraud_probability DOUBLE PRECISION CHECK (fraud_probability BETWEEN 0 AND 1),
    uncertainty DOUBLE PRECISION CHECK (uncertainty BETWEEN 0 AND 1),
    model_version VARCHAR(200),
    reason VARCHAR(30) NOT NULL CHECK (reason IN ('LOW_RISK', 'HIGH_PROBABILITY', 'HIGH_UNCERTAINTY', 'FALLBACK')),
    rules_version INTEGER NOT NULL REFERENCES decision_rules(version),
    inference_ms BIGINT CHECK (inference_ms >= 0),
    decided_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((reason = 'FALLBACK' AND decision = 'REVIEW' AND fraud_probability IS NULL AND uncertainty IS NULL)
        OR (reason <> 'FALLBACK' AND fraud_probability IS NOT NULL AND uncertainty IS NOT NULL AND model_version IS NOT NULL))
);

CREATE TABLE review_cases (
    id BIGSERIAL PRIMARY KEY,
    transaction_id VARCHAR(100) NOT NULL UNIQUE REFERENCES risk_decisions(transaction_id),
    status VARCHAR(10) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    assigned_analyst VARCHAR(100),
    final_decision VARCHAR(10) CHECK (final_decision IN ('APPROVED', 'REJECTED')),
    comment TEXT,
    opened_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at TIMESTAMPTZ,
    CHECK ((status = 'OPEN' AND final_decision IS NULL AND closed_at IS NULL)
        OR (status = 'CLOSED' AND assigned_analyst IS NOT NULL AND final_decision IS NOT NULL
            AND comment IS NOT NULL AND length(trim(comment)) > 0 AND closed_at IS NOT NULL))
);
CREATE INDEX review_cases_status_idx ON review_cases (status, opened_at);

CREATE TABLE outbox_events (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    routing_key VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);
CREATE INDEX outbox_pending_idx ON outbox_events (id) WHERE published_at IS NULL;
