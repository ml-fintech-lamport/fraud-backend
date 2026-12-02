-- Reference only: each producer copies this into its own versioned Flyway migration.
-- Deliberately not under db/migration: adding the library must not run shared migrations.
CREATE TABLE outbox_events (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    routing_key VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ
);
CREATE INDEX outbox_pending_idx ON outbox_events (id) WHERE published_at IS NULL;
CREATE INDEX outbox_published_idx ON outbox_events (published_at, id) WHERE published_at IS NOT NULL;
