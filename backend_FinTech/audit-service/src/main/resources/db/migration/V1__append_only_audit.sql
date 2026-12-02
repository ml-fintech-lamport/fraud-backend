CREATE TABLE audit_log (
    id BIGSERIAL PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    occurred_at TIMESTAMPTZ NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    actor_type TEXT NOT NULL CHECK (actor_type IN ('USER','SERVICE')),
    actor VARCHAR(100) NOT NULL,
    action TEXT NOT NULL CHECK (action IN ('TRANSACTION_EVALUATED','REVIEW_COMPLETED','RULES_CHANGED',
        'USER_CREATED','USER_STATUS_CHANGED','USER_LOCKED','CUSTOMER_CREATED','CUSTOMER_UPDATED')),
    transaction_id VARCHAR(100),
    details_json JSONB NOT NULL
);
CREATE INDEX audit_transaction ON audit_log (transaction_id, occurred_at, id);
CREATE INDEX audit_timeline ON audit_log (occurred_at DESC, id DESC);
CREATE INDEX audit_action ON audit_log (action, occurred_at DESC);
CREATE FUNCTION reject_audit_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only';
END;
$$;
CREATE TRIGGER audit_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION reject_audit_change();
REVOKE ALL ON audit_log FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO audit_app;
GRANT SELECT, INSERT ON audit_log TO audit_app;
GRANT USAGE ON SEQUENCE audit_log_id_seq TO audit_app;
