CREATE TABLE outbox_events (
                               id           UUID         PRIMARY KEY,
                               event_type   VARCHAR(50)  NOT NULL,
                               payload      TEXT         NOT NULL,
                               occurred_at  TIMESTAMPTZ  NOT NULL,
                               published_at TIMESTAMPTZ,
                               attempts     INTEGER      NOT NULL DEFAULT 0,
                               last_error   VARCHAR(200),
                               CONSTRAINT outbox_type_customer_only CHECK (event_type ~ '^customer\.[a-z_.]+$')
    );

CREATE INDEX idx_outbox_pending ON outbox_events (occurred_at) WHERE published_at IS NULL;