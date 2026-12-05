CREATE INDEX outbox_published_idx ON outbox_events (published_at, id) WHERE published_at IS NOT NULL;
