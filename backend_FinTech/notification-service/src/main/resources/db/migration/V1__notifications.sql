CREATE TABLE notifications (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    type TEXT NOT NULL CHECK (type IN ('BLOCK','REVIEW','SYSTEM')),
    transaction_id VARCHAR(100),
    case_id BIGINT,
    message VARCHAR(500) NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','SENT','FAILED')),
    attempts INTEGER NOT NULL DEFAULT 0,
    is_read BOOLEAN NOT NULL DEFAULT false,
    read_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at TIMESTAMPTZ
);
CREATE INDEX notification_recent ON notifications (created_at DESC, id DESC);
CREATE INDEX notification_read ON notifications (is_read, created_at DESC, id DESC);
-- Keep the compact event identity after retention removes the dashboard row.
CREATE TABLE notification_receipts (event_id UUID PRIMARY KEY);
