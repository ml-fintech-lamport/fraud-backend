# api-gateway

Single public entry point of the platform. It checks the JWT, applies quotas, adds or replaces the trace id and routes
`/api/v1/**` to the services. It never routes `/internal/**`.

| | |
| --- | --- |
| Application port | `8080` |
| Management port | `9090` (`health`, `prometheus` only) |
| Owner | B |

## Routes

| Path | Service | Roles allowed at the gateway |
| --- | --- | --- |
| `/api/v1/auth/login`, `/api/v1/auth/refresh` | auth-service | public |
| `/api/v1/auth/**` (other) | auth-service | token required, fine rules in the service |
| `/api/v1/customers/**` | customer-service | token required, fine rules in the service |
| `/api/v1/notifications/**` | notification-service | `ANALYST`, `ADMIN` |
| `/api/v1/audit/**`, `/api/v1/simulator/**` | audit-service, simulator-control | `ADMIN` |
| `/api/v1/transactions/**`, `/api/v1/review-cases/**`, `/api/v1/decision-rules/**` | A's services | token required, fine rules in the service |
| `/internal/alerts` | none | refused (`404`, as if it did not exist) |
| anything else | none | refused (`403`, `denyAll`) |

## Configuration

| Variable | Default | Meaning |
| --- | --- | --- |
| `AUTH_URL`, `CUSTOMER_URL`, `AUDIT_URL`, `NOTIFICATION_URL`, `TRANSACTION_URL`, `RISK_URL`, `SIMULATOR_URL` | `http://localhost:80xx` | downstream addresses |
| `JWT_PUBLIC_KEYS_DIR` | `keys/public` | directory of public keys, one file per `kid` (RS256 only) |
| `RATE_LIMIT_PER_MINUTE` | `120` | quota per user (`sub`) |
| `RATE_LIMIT_SYSTEM_PER_MINUTE` | `1200` | quota for the `SYSTEM` role |
| `LOGIN_RATE_LIMIT_PER_MINUTE` | `10` | quota per client IP on `login` and `refresh` |
| `TRUSTED_PROXIES` | `0` | number of proxies in front of the gateway, used to read the real client IP |
| `MAX_REQUEST_BYTES` | `1MB` | maximum body size (`413` above) |
| `GATEWAY_ALLOWED_ORIGINS` | empty | exact CORS origins separated by commas, never `*` |

Timeouts are set in `application.yml`: connect 2 s, response 10 s (`503` when the service is stopped, `504` when it is
too slow). The cluster deployment may override them.

## Health

- Liveness and readiness on the management port: `/actuator/health/liveness`, `/actuator/health/readiness`.
- Readiness looks at the application state only, never at the services behind it.
- Metrics: `/actuator/prometheus` on port `9090`.

## Tests

`mvn -pl backend_FinTech/api-gateway test`. The rule to test table is in `docs/B_RULES_TRACEABILITY.md`.

## Known limits

Quotas are counted **per replica** (in memory), so with two replicas a user can make twice the configured number of
calls. See `docs/B_LIMITS_AND_DEMO.md`.
