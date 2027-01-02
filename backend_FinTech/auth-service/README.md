# auth-service

Accounts, login, refresh tokens and the signing of access tokens (RS256). It owns the only private key of the platform.

| | |
| --- | --- |
| Port | `8084` |
| Database | `auth_db` (Flyway migrations at startup) |
| Owner | B |

## Endpoints

| Method and path | Who | Notes |
| --- | --- | --- |
| `POST /api/v1/auth/login` | public | same `401` for unknown email, wrong password, disabled account |
| `POST /api/v1/auth/refresh` | public | rotates the refresh token, a replayed token revokes the whole family |
| `POST /api/v1/auth/logout` | authenticated | revokes the refresh token sent in the body |
| `POST /api/v1/auth/users`, `GET /api/v1/auth/users`, `PATCH /api/v1/auth/users/{id}/status` | `ADMIN` | create, list, enable or disable an account |
| `POST /internal/auth/service-token` | services | never routed by the gateway |

## Tokens

- Access token: RS256 with `kid`, 15 minutes (`auth.jwt.access-ttl-minutes`).
- Refresh token: random opaque value, 8 hours (`auth.jwt.refresh-ttl-hours`), stored only as a SHA-256 hash.
- Five wrong passwords lock the account for 15 minutes (`auth.login.max-failures`, `auth.login.lock-minutes`).
- A disabled account cannot refresh, but its access tokens stay valid until they expire (15 minutes at most).

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local `auth_db` | database, no default password |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | `localhost`, `5672`, empty, empty, `fraud` | broker |
| `JWT_PRIVATE_KEY_PATH` | `keys/private/k1.pem` | private key, a mounted file, never in the repository or the image |
| `JWT_PUBLIC_KEY_PATH` | `keys/public/k1.pem` | public key |
| `JWT_ACTIVE_KID` | `k1` | key id written in the tokens |
| `BOOTSTRAP_ADMIN_PASSWORD`, `BOOTSTRAP_ANALYST_PASSWORD`, `BOOTSTRAP_SYSTEM_PASSWORD`, `BOOTSTRAP_SERVICE_TRANSACTION_PASSWORD` | empty | passwords of the accounts created at the first start |
| `IMPORTED_OUTBOX_ENABLED` | `false` | publishes the outbox to RabbitMQ |

The four initial accounts are created only if they do not exist, so a second start creates nothing.

## Events (outbox, same transaction as the data)

`user.created`, `user.status_changed` and `user.locked`. The payload holds identifiers, never an email or a
name. A change that changes nothing publishes nothing.

## Health

`/actuator/health/readiness` depends on the application and the database, not on RabbitMQ. `/actuator/prometheus` for
metrics.

## Tests

`mvn -pl backend_FinTech/auth-service test` (needs Docker for the database tests). The rule to test table is in
`docs/B_RULES_TRACEABILITY.md`.

## Known limits

Expired refresh tokens are not purged yet. See `docs/B_LIMITS_AND_DEMO.md`.
