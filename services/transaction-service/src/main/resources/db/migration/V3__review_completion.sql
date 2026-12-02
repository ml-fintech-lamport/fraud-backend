-- Keep early review completion durable until the risk response is stored.
CREATE TABLE transaction_reviews (
    transaction_id VARCHAR(100) PRIMARY KEY REFERENCES transactions(transaction_id),
    case_id BIGINT NOT NULL UNIQUE CHECK (case_id > 0),
    final_decision VARCHAR(10) NOT NULL CHECK (final_decision IN ('APPROVED', 'REJECTED')),
    reviewed_at TIMESTAMPTZ NOT NULL,
    event_id UUID NOT NULL UNIQUE
);

-- Detect reuse of an event ID with different business content; older markers remain valid.
ALTER TABLE processed_events ADD COLUMN review_fingerprint CHAR(64);
