ALTER TABLE idempotency_keys
    ADD COLUMN last_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;

CREATE INDEX idempotency_keys_pending_attempt_idx
    ON idempotency_keys (last_attempt_at, idempotency_key)
    WHERE response_json IS NULL;
