# audit-service

Append-only audit trail. It consumes the platform events and stores one row per event, and lets an administrator read
them. It calls no other service.

| | |
| --- | --- |
| Port | `8085` |
| Database | `audit_db` |
| Owner | B |

## Endpoints (read only, `ADMIN` only)

| Method and path | Notes |
| --- | --- |
| `GET /api/v1/audit` | filter by action and by interval (`from` must not be after `to`), page size capped |
| `GET /api/v1/audit/transactions/{transactionId}` | history of one transaction, sorted by `occurred_at`, then `id` |

There is no endpoint that writes.

## How the data is protected

- `audit_log` accepts inserts only: the application role has `SELECT` and `INSERT`, and a trigger refuses `UPDATE`,
  `DELETE` and `TRUNCATE`, even for the owner.
- Migrations run with the owner in a separate job. The application starts with `audit_app` and Flyway is **disabled**
  in the application (`spring.flyway.enabled=false`).
- `details_json` is built from an allow list per event type: no transaction feature, no email, no name.
- One row at most per event (`ON CONFLICT (event_id) DO NOTHING`).
- A database constraint lists the known actions: a new action needs a migration, a mapper, an allow list entry and a test.

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local `audit_db`, `audit_app`, none | database, no default password |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | `localhost`, `5672`, none, none, `fraud` | broker |
| `JWT_PUBLIC_KEYS_DIR` | none | directory of public keys |

The consumer reads the queue `audit.q`. An invalid message (missing `event_id` or `type`, unknown type, bad data) is refused without retry. A database
problem is retried.

## Health

`/actuator/health/readiness` depends on the application and the database. `/actuator/prometheus` for metrics.

## Tests

`mvn -pl backend_FinTech/audit-service test` (needs Docker for the database tests). The rule to test table is in
`docs/B_RULES_TRACEABILITY.md`.
