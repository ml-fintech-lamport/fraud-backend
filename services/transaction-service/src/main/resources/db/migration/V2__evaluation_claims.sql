-- A short database claim fences concurrent evaluations without holding a
-- connection across customer/risk calls. A process crash is recoverable by expiry.
ALTER TABLE idempotency_keys
    ADD COLUMN evaluation_token UUID,
    ADD COLUMN evaluation_lease_until TIMESTAMPTZ,
    ADD CONSTRAINT evaluation_claim_pair CHECK (
        (evaluation_token IS NULL) = (evaluation_lease_until IS NULL)),
    ADD CONSTRAINT completed_evaluation_has_no_claim CHECK (
        response_json IS NULL OR evaluation_token IS NULL);
