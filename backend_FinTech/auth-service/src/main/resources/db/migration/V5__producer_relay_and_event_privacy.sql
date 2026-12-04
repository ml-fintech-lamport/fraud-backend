-- Previous producers used email addresses for actors. Preserve event IDs, order and delivery state.
UPDATE outbox_events
SET body = (body::jsonb #- '{payload,email}')::text
WHERE routing_key = 'user.created' AND body::jsonb -> 'payload' ? 'email';

WITH actors AS (
    SELECT seq, body::jsonb AS envelope,
           CASE routing_key WHEN 'user.created' THEN 'created_by' ELSE 'changed_by' END AS field
    FROM outbox_events WHERE routing_key IN ('user.created', 'user.status_changed')
)
UPDATE outbox_events e
SET body = jsonb_set(a.envelope, ARRAY['payload', a.field], to_jsonb(COALESCE(
    (SELECT u.id::text FROM users u WHERE u.email = a.envelope -> 'payload' ->> a.field),
    'legacy-actor')))::text
FROM actors a
WHERE e.seq = a.seq AND a.envelope -> 'payload' ->> a.field LIKE '%@%';

ALTER TABLE outbox_events ADD COLUMN last_error VARCHAR(200);
CREATE VIEW outbox_relay_events AS
SELECT seq AS id, event_id, routing_key, body AS payload, created_at, published_at, attempts, last_error
FROM outbox_events;
