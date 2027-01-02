# customer-service

Customer records and their risk profile. `GET /api/v1/customers/{id}` is on the critical path of a payment
(transaction-service calls it), so it reads by the unique index only and never loads the profile.

| | |
| --- | --- |
| Port | `8083` |
| Database | `customer_db` (Flyway migrations at startup) |
| Owner | B |

## Endpoints

| Method and path | Roles |
| --- | --- |
| `POST /api/v1/customers` | `ADMIN` (creates the customer and its profile in one transaction) |
| `PUT /api/v1/customers/{customerId}` | `ADMIN` (the identifier never changes; an update that changes nothing writes nothing) |
| `GET /api/v1/customers/{customerId}` | `SERVICE`, `ANALYST`, `ADMIN` |
| `GET /api/v1/customers` | `ANALYST`, `ADMIN` (paginated, filter by risk level, page size capped) |
| `GET /api/v1/customers/{customerId}/risk-profile` | `ANALYST`, `ADMIN` |

`customerId` is `C-` followed by digits. A malformed identifier answers `404`.

## Risk profile

Each `transaction.evaluated` event increases `transaction_count`, and `alert_count` when the decision is `BLOCK` or
`REVIEW`. The level goes `LOW`, `MEDIUM`, `HIGH` with the thresholds below and never goes down. Each event is counted
once (table `processed_evaluations`).

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local `customer_db` | database, no default password |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | `localhost`, `5672`, empty, empty, `fraud` | broker |
| `JWT_PUBLIC_KEY_PATH` | `keys/public/k1.pem` | public key to verify access tokens |
| `CUSTOMER_PROFILE_CONSUMER_ENABLED` | `false` | starts the consumer of `transaction.evaluated` |
| `CUSTOMER_PROFILE_QUEUE` | `customer-profile.q` | queue read by the consumer |
| `RISK_MEDIUM_THRESHOLD`, `RISK_HIGH_THRESHOLD` | `3`, `10` | alert counts for `MEDIUM` and `HIGH` |
| `IMPORTED_OUTBOX_ENABLED` | `false` | publishes the outbox to RabbitMQ |

## Events

Outbox, same transaction as the data: `customer.created`, `customer.updated`. The payload holds `customer_id`, the
author (`sub` of the token, never the body) and the **names** of the changed fields, never their values.

Consumed: `transaction.evaluated`. An invalid event is rejected without retry. A database problem is retried.

## Health

`/actuator/health/readiness` depends on the application and the database, **not** on RabbitMQ: a broker outage must not
remove this service from payment traffic. `/actuator/prometheus` for metrics.

## Tests

`mvn -pl backend_FinTech/customer-service test` (needs Docker for the database tests). The rule to test table is in
`docs/B_RULES_TRACEABILITY.md`.

## Known limits

No purge of the `processed_evaluations` table yet. See `docs/B_LIMITS_AND_DEMO.md`.
