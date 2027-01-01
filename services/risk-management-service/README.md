# risk-management-service — Person A

Current integration: [HTTP APIs, JWT, startup and failure behavior](../../docs/FINTECH_INTEGRATION.md). The application-layer notes below predate this integration; business endpoints are now authenticated and wired. Shared event publication and review finalization remain pending.

Java 21, Spring Boot 4.1.3, port 8082, PostgreSQL database `risk_db`. Build from the repository root using `./mvnw -pl services/risk-management-service -am package`.

The application layer assesses risk through `RiskAssessmentService.assess`: it calls ML through a bounded HTTP client and circuit breaker, applies database rules, and saves the decision, optional review case and outbox events atomically. ReviewCaseService and DecisionRulesService also implement role-protected review handling and versioned rule administration; see [their behavior and provisional contracts](../../docs/REVIEW_RULES_SLICE.md). Business HTTP endpoints and JWT integration are pending; non-management routes remain denied.

| Variable | Value |
| --- | --- |
| `RULES_MAX_PAGE_SIZE` / `REVIEW_MAX_PAGE_SIZE` | `100` each; maximum application page sizes |
| `REVIEW_ALLOWED_COMMENTS` | Empty by default; comma-separated exact allowed comments pending C17; new closures fail until configured |
| `DB_URL` | Defaults to `jdbc:postgresql://localhost:5432/risk_db`; Compose supplies its internal hostname |
| `DB_USER` | Required; local account `risk_app` |
| `DB_PASSWORD` | Required; read from ignored `.env`/secret configuration |
| `ML_PREDICT_URL` | `http://localhost:8000/predict`; Compose uses `http://ml-service:8000/predict` |
| `ML_CONNECT_TIMEOUT` | `500ms`; provisional connection budget |
| `ML_REQUEST_TIMEOUT` | `1500ms`; provisional budget including response body |
| `ML_CIRCUIT_WINDOW_SIZE` | `10`; recent-call count window |
| `ML_CIRCUIT_MINIMUM_CALLS` | `5`; completed availability outcomes required before opening |
| `ML_CIRCUIT_FAILURE_THRESHOLD` | `50`; percentage of unavailable results that opens the circuit |
| `ML_CIRCUIT_OPEN_WAIT` | `30s`; cooldown before a request may trigger recovery probes |
| `ML_CIRCUIT_HALF_OPEN_CALLS` | `2`; allowed concurrent/completed probes while half-open |

Readiness at `/actuator/health/readiness` includes the database. Liveness at `/actuator/health/liveness` does not. Metrics are at `/actuator/prometheus`. These endpoints must remain internal in deployment. Flyway owns schema changes; JPA validates instead of creating schema. No business rules are seeded without agreement on thresholds. See the root README for startup and current limitations.

## Assessment behavior

Before advertising readiness, risk initializes Spring MVC and the assessment JSON and validation metadata. Its inference HTTP client attempts one `GET /health` with a one-second budget. This warms the connection without submitting a prediction or creating a decision. ML availability remains independent of risk readiness.

- Existing `transactionId`: return the stored result before reading rules or calling ML. Transaction-service will enforce matching request content; this internal service treats the transaction ID as the decision identity. C09 still needs agreement before the HTTP API is exposed.
- New assessment: require one active database rule version, then call ML outside the database transaction. Missing rules fail without creating a decision. The two applied thresholds are snapshotted in migration V2; V1 is unchanged.
- Unavailable ML (transport I/O failure, timeout or HTTP 5xx), or a circuit-rejected call: persist REVIEW/FALLBACK with null scores, model version and inference time. HTTP 4xx, redirects, invalid JSON, mismatched transaction IDs, missing fields and invalid values raise `MlContractException` and persist nothing. These errors do not count as circuit availability failures or successes. This C11 policy is provisional.
- Concurrent assessments may both call ML. PostgreSQL's unique transaction ID chooses one committed decision; the other caller returns that result. Only the winning insert creates a review case and events. There is no claim of exactly one inference call.
- REVIEW opens one case. All decisions write `transaction.evaluated`; BLOCK also writes `transaction.blocked`, and REVIEW also writes `transaction.review`. An event-write failure rolls back the entire operation.
- Outbox writes use the reusable `fraud-outbox` library. With `OUTBOX_ENABLED=true`, the scheduled relay publishes confirmed persistent messages and retains unconfirmed/unroutable events for retry. Publication defaults to off until shared event contracts/topology are agreed. Integration into B's services remains pending.

The ML request forwards only `transaction_id` and numeric `features`. Valid trace IDs use `[A-Za-z0-9_-]{1,64}`; invalid/missing IDs are replaced once and the same ID is used for ML and events. No feature values enter the outbox. See [the provisional contracts](../../docs/RISK_ASSESSMENT_SLICE.md) for unresolved integration decisions. Internal authentication and measured production settings remain pending.

## ML outage protection

The core Resilience4j 2.4.0 circuit breaker wraps the existing HTTP client, without a Spring Boot-specific starter or AOP proxy. Each risk instance has its own circuit. It rejects calls during the open cooldown and while all half-open permits are occupied. Rejected calls make no HTTP request and return missing prediction to the existing risk engine. After the cooldown, incoming traffic triggers probes; there is no background polling thread. Failed probes reopen the circuit, while sufficient successful probes close it.

Transport/timeout/5xx empty results count as failures. Contract errors, interrupted calls and unexpected exceptions propagate and are excluded from circuit statistics; ignored half-open errors release their permit. An already-interrupted caller fails even when the circuit is open. The HTTP deadline still covers response-body consumption. No automatic retries are installed (at most one HTTP attempt per permitted inference), so this change does not multiply the existing latency budget. The slow-call threshold equals the whole-response deadline; a 100% slow-call rate can also open the circuit after the minimum sample.

Compose forwards all the ML tuning variables above. Values are provisional development defaults; C14 still requires measurements/agreement. A circuit breaker does not cap ordinary closed-state concurrency. Database readiness remains independent of ML/circuit state so risk can serve fallback decisions during an ML outage.

Prometheus exposes `risk_ml_circuit_state{state="closed|open|half_open|..."}` (one for the active state) and `risk_ml_fallbacks_total{cause="unavailable|circuit_rejected"}`. These counters measure missing-prediction returns, not committed decisions: a later database rollback can still occur. They contain no transaction/customer labels. See the [Resilience4j state-machine documentation](https://resilience4j.readme.io/docs/circuitbreaker) for the underlying circuit semantics.

## Focused verification

`./mvnw verify` runs two engine checks, two local HTTP-client checks and two circuit checks. The circuit checks use a local HTTP server and a controllable clock to verify opening, cooldown, failed/successful recovery, bounded half-open probes, contract-error handling, interruption and metrics without cooldown sleeps. Four additional PostgreSQL checks verify review ownership/concurrent closure and rule version changes through real method-security and transaction proxies, including rollback and historical assessment replay. Two assessment PostgreSQL checks run only when `TEST_RISK_DB_URL`, `TEST_RISK_DB_USER` and `TEST_RISK_DB_PASSWORD` are provided; fallback persistence now uses the real configured client behind an open circuit. A third risk integration check enables the scheduler and verifies delivery of committed assessment events when `TEST_RABBIT_HOST`, `TEST_RABBIT_USER` and `TEST_RABBIT_PASSWORD` are also supplied. Use a development database and broker: the checks use random schemas and topology, then remove only their own data. The reactor also checks the outbox library.

```bash
# Supply credentials through your shell/secret configuration; do not commit them.
export TEST_RISK_DB_URL=jdbc:postgresql://localhost:5432/risk_db
export TEST_RISK_DB_USER=risk_app
export TEST_RISK_DB_PASSWORD="$RISK_DB_PASSWORD"
./mvnw -pl services/risk-management-service -am verify
```

These checks cover concurrency/replay, threshold snapshots, rollback after a failed second outbox insert, missing rules, invalid ML and fallback/approve/block persistence. Without the test database variables, Maven reports the database checks as skipped.

From the repository root, `bash scripts/verify_local.sh` starts Compose PostgreSQL/RabbitMQ and runs the existing checks with local credentials. See [the outbox README](../../libraries/fraud-outbox/README.md) for producer integration and delivery guarantees.

## Outbox settings

| Variable | Default / purpose |
| --- | --- |
| `OUTBOX_ENABLED` | `false`; enable only with provisioned exchange/bindings |
| `OUTBOX_EXCHANGE` | `fraud.events` |
| `OUTBOX_BATCH_SIZE` / `OUTBOX_POLL_INTERVAL` | `20` / `1000ms` |
| `OUTBOX_CONFIRM_TIMEOUT` / `OUTBOX_TRANSACTION_TIMEOUT_SECONDS` | `2s` / `60`; transaction budget covers the whole batch |
| `OUTBOX_RETENTION_DAYS` / `OUTBOX_CLEANUP_INTERVAL` | `0` (no deletion) / `1h`; agree retention before enabling |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` / `RABBITMQ_VHOST` | `localhost` / `5672` / `fraud`; Compose supplies `rabbitmq` as host |
| `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | Required when relay is enabled |
| `RABBITMQ_CONNECTION_TIMEOUT` | `2s` |

These are application environment variables. Compose passes the enabled flag and broker credentials; use a Compose override for additional tuning. The relay never declares shared queues/exchanges. Metrics expose `outbox_pending_events` and `outbox_publish_failures_total`. Broker failure leaves committed rows pending and does not change database-based readiness.
