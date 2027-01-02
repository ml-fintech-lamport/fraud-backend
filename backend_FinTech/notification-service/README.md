# notification-service

Notifications for the analysts: blocked transactions, cases to review and system alerts coming from Alertmanager.
The database row **is** the dashboard notification. E-mail is an optional extra channel.

| | |
| --- | --- |
| Port | `8086` |
| Database | `notification_db` (Flyway migrations at startup) |
| Owner | B |

## Endpoints

| Method and path | Who | Notes |
| --- | --- | --- |
| `GET /api/v1/notifications` | `ANALYST`, `ADMIN` | newest first, filters `unread` and `type`, page size capped |
| `GET /api/v1/notifications/unread-count` | `ANALYST`, `ADMIN` | |
| `PATCH /api/v1/notifications/{id}/read` | `ANALYST`, `ADMIN` | read state is shared by the whole team |
| `POST /internal/alerts` | Alertmanager | secret token, never routed by the gateway |

## Alert webhook

- The call needs the token in `ALERT_WEBHOOK_TOKEN` (compared in constant time). Without it: `401`.
- Only alerts with status `firing` create a notification. A `resolved` alert is ignored.
- The identifier of the notification is derived from the alert fingerprint and its start date: the same alert sent again
  is stored once, a new occurrence is a new notification.
- The text comes from the `summary` annotation, control characters are removed, e-mail addresses are replaced by
  `[redacted]`, and it is cut at 500 characters. More than 1000 alerts in one call are refused.
- If a delivery must be retried, the answer is `503` so that Alertmanager sends it again later.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local `notification_db`, `notification_app`, none | database, no default password |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | `localhost`, `5672`, none, none, `fraud` | broker |
| `JWT_PUBLIC_KEYS_DIR` | none | directory of public keys |
| `ALERT_WEBHOOK_TOKEN` | none (required) | secret of the webhook |
| `NOTIFICATIONS_EMAIL_ENABLED` | `false` | enables the e-mail channel |
| `MAIL_HOST`, `MAIL_PORT`, `MAIL_FROM`, `MAIL_TO` | `localhost`, `1025`, `antifraud@localhost`, `analysts@localhost` | SMTP server and addresses |
| `SEND_MAX_ATTEMPTS` | `3` | delivery attempts |
| `RETENTION_DAYS` | `30` | read notifications older than this are deleted, unread ones never |
| `NOTIFICATION_PURGE_INTERVAL_MS` | `3600000` | interval of the purge job |
| `PAGE_MAX_SIZE` | `100` | maximum page size |

The consumer reads the queue `notification.q`. An invalid event is rejected without retry, a database problem is
retried.

## Health

`/actuator/health/readiness` depends on the application and the database. `/actuator/prometheus` for metrics.

## Tests

`mvn -pl backend_FinTech/notification-service test` (needs Docker for the database tests). The rule to test table is in
`docs/B_RULES_TRACEABILITY.md`.
