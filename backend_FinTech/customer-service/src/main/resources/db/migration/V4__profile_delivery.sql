-- Keep the UUID primary key and every existing envelope. A separate sequence orders relay work.
ALTER TABLE outbox_events ADD COLUMN relay_seq BIGSERIAL UNIQUE;
CREATE INDEX idx_customer_relay_pending ON outbox_events (relay_seq) WHERE published_at IS NULL;
CREATE VIEW outbox_relay_events AS
SELECT relay_seq AS id, id AS event_id, event_type AS routing_key, payload,
       occurred_at AS created_at, published_at, attempts, last_error
FROM outbox_events;

CREATE TABLE processed_evaluations (
    event_id UUID PRIMARY KEY,
    transaction_id VARCHAR(100) NOT NULL,
    customer_id VARCHAR(12) NOT NULL,
    decision VARCHAR(10) NOT NULL CHECK (decision IN ('APPROVE','REVIEW','BLOCK')),
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
