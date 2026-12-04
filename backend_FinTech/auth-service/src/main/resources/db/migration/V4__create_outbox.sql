CREATE TABLE outbox_events (
                               seq          BIGSERIAL    PRIMARY KEY,
                               event_id     UUID         NOT NULL UNIQUE,
                               routing_key  VARCHAR(100) NOT NULL,
                               body         TEXT         NOT NULL,
                               created_at   TIMESTAMPTZ  NOT NULL,
                               published_at TIMESTAMPTZ,
                               attempts     INTEGER      NOT NULL DEFAULT 0
);

-- n'indexe que les lignes à publier : l'index reste minuscule
CREATE INDEX idx_outbox_pending ON outbox_events (seq) WHERE published_at IS NULL;