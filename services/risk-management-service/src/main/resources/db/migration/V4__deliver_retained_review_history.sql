-- Earlier stacks published review.completed only to transaction-service. Preserve every event ID
-- and make those retained envelopes available to the new audit binding on upgrade.
UPDATE outbox_events SET published_at = NULL
WHERE routing_key = 'review.completed' AND published_at IS NOT NULL;
