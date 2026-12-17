# Backend team handoff

Updated 8 December 2026. Person A maintains transaction processing, risk and review, ML inference, simulator control and the reusable outbox relay. Person B maintains the gateway, identity, customer profiles, audit and notifications. All five B services participate in the local integration.

DevOps builds both Python images from the root of `fraud-backend` using [the ML Dockerfile](../services/ml-service/Dockerfile) and [the simulator-control Dockerfile](../services/simulator-control/Dockerfile). The ML team supplies the versioned artifacts and reference predictions. Mount the selected artifacts read-only at `MODEL_PATH` (default `/models`), configure `MODEL_ADAPTER=module:factory`, and include that Python module and its dependencies in the ML image. The factory loads the selected version at process startup. Roll out a new pod to load a new version. Until the adapter loads, `/health` returns 200 and `/ready` returns 503. DevOps resolves the version from MLflow before startup.

## Run the team demo

Clone the `main` branch of `ml-fintech-lamport/fraud-backend`. Use Linux, macOS or WSL2 with Docker integration. From the directory containing `compose.yaml`, run the following with Docker Compose v2.24.4 or newer, Python 3 and OpenSSL installed.

```bash
python3 scripts/team_demo.py
```

The command builds the backend applications, loads the released console image, starts the **antifraud-team-demo** project, creates three customers and initializes demo thresholds when no active rules exist. It uses its own database and broker volumes. The first build downloads dependencies. The demo allows up to ten minutes for API readiness on a small Docker VM. If startup is interrupted, rerun the command. Customer seeding checks the customer ID after a timeout before trying another creation. Existing demo customers and rules are preserved. The console's React source and Dockerfile live in [fraud-frontend](https://github.com/ml-fintech-lamport/fraud-frontend).

| Open | Address | Credentials |
| --- | --- | --- |
| Console | http://localhost:15173 | `admin@bank.internal` with `BOOTSTRAP_ADMIN_PASSWORD` from your generated `.env` |
| Analyst console | http://localhost:15173 | `analyst1@bank.internal` with `BOOTSTRAP_ANALYST_PASSWORD` |
| Gateway | http://localhost:18080 | JWT from `POST /api/v1/auth/login` |
| Gateway readiness and metrics | http://localhost:19090/actuator/health/readiness and http://localhost:19090/actuator/prometheus | Local management port |
| RabbitMQ management | http://localhost:15673 | `RABBITMQ_USER` and `RABBITMQ_PASSWORD` from your own `.env`. Select vhost `fraud`. |

1. Sign in as ADMIN and open **Simulator → Known cases**. Run `approve`, `block` and `review`. Each fixture pins model `synthetic-team-demo-v1` and rule version 1. Running them creates real transactions in the demo database.
2. As ANALYST, claim the open review and close it with `APPROVED` and comment `CUSTOMER_CONFIRMED`. The transaction reaches `FINALIZED` after the completion event arrives. Its original evaluation response is preserved for idempotent replays.
3. The frontend team can read `GET /api/v1/notifications` as ANALYST and `GET /api/v1/audit/transactions/{transactionId}` as ADMIN. Customer counters are available at `GET /api/v1/customers/{customerId}/risk-profile`. In RabbitMQ, inspect each queue's delivery rate and consumer count. Healthy consumers can drain a queue before you open the UI.

Stop the demo with `python3 scripts/team_demo.py stop`. Named volumes retain your demo data. Each teammate generates their own credentials and signing keys.

## Integrate by interface

| Team | Starting point | Deliverable or decision still needed |
| --- | --- | --- |
| Frontend | [Public backend OpenAPI](../contracts/http/backend.v1.yaml), [transactions](../contracts/http/transactions-evaluate.v1.yaml), [shared error body](../contracts/http/common.v1.yaml), [simulator control](../contracts/http/simulator-control.openapi.json) | Wire audit and notification screens to the supplied endpoints. Mark-read is shared by the analyst team. Audit history is chronological. |
| ML / data | [Inference OpenAPI](../contracts/http/ml-service.openapi.json), [candidate 29-feature schema](../contracts/ml/features.ulb.v1.proposed.json), [adapter interface](../services/ml-service/app/predictor.py) | Supply the trained model, fitted preprocessing, calibration, uncertainty definition, ordered feature names, version and reference predictions. Confirm the role of `Time` and the duplicate policy. Provide authorized held-out rows and version-pinned expected cases. |
| DevOps / CI | [Compose stack](../compose.yaml), [internal interfaces](../contracts/http/internal.v1.yaml), [broker topology](../infra/rabbitmq/review-definitions.json), [isolated verification](../scripts/verify_http_integration.py) | Build/publish the images, deploy the migration job and application pods, configure Secrets, NetworkPolicies and workload sizing. Gateway quotas are per replica. |
| Monitoring | Java `/actuator/prometheus`, ML and control `/metrics`, internal Alertmanager webhook. [Event schema](../contracts/events/events.v1.json) and [ten examples](../contracts/events/examples.v1.jsonl) | Supply Prometheus scrape configuration, rules, receivers and Grafana dashboards. |

### V1 deployment contract

- Public Java and simulator-control API errors use `application/json` and [ErrorResponse](../contracts/http/common.v1.yaml). It requires `timestamp`, `status`, `error`, `message`, `path`, `traceId` and a string array `details`. The internal ML API has its [own contract](../contracts/http/ml-service.openapi.json).
- Admission checks that the customer exists. An existing suspended customer follows ordinary risk evaluation. A confirmed missing customer returns HTTP 422 with `CUSTOMER_NOT_FOUND`. For deployment smoke tests, use the versioned cases `approve`, `block` and `review`. The public decision reasons are `LOW_RISK`, `HIGH_PROBABILITY`, `HIGH_UNCERTAINTY` and `FALLBACK`. A status-based reason such as `CUSTOMER_UNVERIFIED` would require a new business rule and a versioned contract change.
- The V1 roles are `SYSTEM`, `ANALYST`, `ADMIN` and `SERVICE`. Seed demo users and configure route permissions for these roles only. A customer is a business record. Transaction evaluation requires a SYSTEM access token and the `Idempotency-Key` header.

The demo rows are hand-written and are suitable for plumbing and load-script development. They cannot measure fraud-model accuracy or production latency. The simulator sends numerical features and keeps the label for evaluation. The demonstration thresholds are 0.80 for fraud probability and 0.25 for uncertainty. A missing model with active rules produces `REVIEW/FALLBACK`.

## Run the standard stack

```bash
bash scripts/prepare_local.sh --console
docker compose -f compose.yaml -f compose.console.yaml --profile apps --profile console up -d --build
```

The standard console uses port 5173. The gateway uses `GATEWAY_PORT` (default 8080), and RabbitMQ management uses 15672. Configure approved thresholds through the ADMIN rules API, set `REVIEW_ALLOWED_COMMENTS`, and provide the model adapter and sample directory when available. The default ML process stays live and returns 503 on `/ready` until it has loaded a model. To install a supplied adapter, include its Python module and runtime dependencies in the ML image and set `MODEL_ADAPTER=module:factory`. Mount its artifacts read-only at `/models`. P2/P3 and DevOps choose any MLflow tracking/registry deployment separately.

The launcher reuses the configured console image or pulls it from GHCR. If a registry pull fails, it can load the AMD64 or ARM64 Docker archive from the matching public frontend release after checking its SHA-256. Set `FRONTEND_IMAGE` to test another published image. [Frontend releases](https://github.com/ml-fintech-lamport/fraud-frontend/releases)

On an existing installation, keep its broker hostname and credentials. Check old explicit overrides in `.env`. Standard delivery uses `IMPORTED_OUTBOX_ENABLED=true`, `CUSTOMER_PROFILE_CONSUMER_ENABLED=true`, `REVIEW_CONSUMER_ENABLED=true` and the five risk routing keys in [.env.example](../.env.example). Preparation grants access and imports the durable bindings on existing local volumes. The risk V4 migration republishes retained historical review completions once for the new audit queue. Earlier events purged before this rollout cannot be reconstructed from the outbox.

| Service | Container port | Database / probe |
| --- | --- | --- |
| api-gateway | 8080, management 9090 | Stateless. Health and metrics on 9090 |
| transaction-service | 8081 | `transaction_db` |
| risk-management-service | 8082 | `risk_db` |
| customer-service | 8083 | `customer_db` |
| auth-service | 8084 | `auth_db` |
| audit-service | 8085 | `audit_db`. Run the same image first with argument `--migrate` and `audit_owner`. Run the API with `audit_app`. |
| notification-service | 8086 | `notification_db` |
| simulator-control | 8087 | `/health`, `/metrics`. ADMIN access through gateway |
| ml-service | 8000 | `/health`, `/ready`, `/metrics`, `/predict` |
| frontend | 8088 | Nginx serves the console and proxies same-origin API requests |

Scrape each Java pod at `/actuator/prometheus` and use `/actuator/health/liveness` and `/actuator/health/readiness` for its Kubernetes probes. The gateway serves all three on its management port 9090. The six other Java services serve them on their application ports 8081–8086. Scrape the two Python services at `/metrics` on the ports in the table. Simulator control has one `/health` probe. The frontend serves HTTP on 8088 and has no native Prometheus endpoint.

PostgreSQL listens on 5432 and RabbitMQ AMQP on 5672. Six application roles isolate the six databases. The generated `backup_reader` and `BACKUP_DB_PASSWORD` support `pg_dump` for each database. Keep the audit-owner password only in the migration job. The frontend uses same-origin requests. An external development frontend can use the exact origins configured via `GATEWAY_ALLOWED_ORIGINS`.

## Broker, notifications and metrics

All services use durable topic exchange `fraud.events` in vhost `fraud`. The generator creates a local management account and separate application accounts. Producers wait for confirms and mandatory returns before marking an outbox row published. Consumers use the envelope's `event_id` to tolerate redelivery. Infrastructure failures retry. Invalid messages go to the queue's DLQ.

| Queue | Consumes | Account |
| --- | --- | --- |
| `transaction-review.q` | `review.completed` | `svc-transaction` |
| `customer-profile.q` | `transaction.evaluated` | `svc-customer` |
| `audit.q` | Evaluation, review completion, rule changes, user creation/status/lock and customer creation/update | `svc-audit` |
| `notification.q` | `transaction.blocked`, `transaction.review` | `svc-notification` |

The dead-letter exchange is `fraud.events.dlx`. DLQs are `transaction-review.dlq`, `customer-profile.q.dlq`, `audit.q.dlq` and `notification.q.dlq`. Auth, risk and customer publish only their own routing keys. Their account names are `svc-auth`, `svc-risk` and `svc-customer`. Each service uses its own generated `<SERVICE>_RABBIT_PASSWORD`. Published-row retention is disabled by default. Coordinate retention and replay before enabling cleanup.

Every evaluation increments the customer transaction count. BLOCK and REVIEW also increment the alert count. The local profile thresholds are three alerts for MEDIUM and ten for HIGH. They are configurable through `RISK_MEDIUM_THRESHOLD` and `RISK_HIGH_THRESHOLD`. These thresholds describe the profile and are independent of the decision engine.

Notification always persists a dashboard row. Optional SMTP uses `NOTIFICATIONS_EMAIL_ENABLED`, `MAIL_HOST`, `MAIL_PORT`, `MAIL_FROM`, `MAIL_TO` and bounded `SEND_MAX_ATTEMPTS`. SMTP can deliver twice if the process dies after sending and before committing the status. Read notifications are purged after `RETENTION_DAYS` (30 by default). Alertmanager posts to `http://notification-service:8086/internal/alerts` with `Authorization: Bearer <ALERT_WEBHOOK_TOKEN>`. Send operational summaries without personal data. A firing alert is deduplicated by fingerprint and start time. Resolved alerts are ignored. Restrict network access to this internal endpoint when deploying.

Useful scrape series include `outbox_pending_events`, `outbox_publish_failures_total`, `risk_decisions_stored{decision}`, `risk_reviews_open`, `ml_predictions_total{outcome}` and `ml_inference_seconds`. The risk gauges read shared database state. Use `max` across replicas that share that database. Scrape each JVM and FastAPI process directly.

## Reproduce the checks

```bash
python3 scripts/init_local_env.py
./mvnw -B clean -DskipTests package
docker compose --profile apps --profile console build
python3 scripts/verify_http_integration.py --review-only --console
```

The last command creates a separate disposable Compose project. Omit `--review-only` for the additional service-outage checks. Use Java 21 for the Maven build. A clean build removes the old auth and customer relay classes when upgrading an existing checkout. The authenticated flow, redelivery, database permissions and all three fixture cases passed against isolated PostgreSQL and RabbitMQ. Optional SMTP recovered after a temporary failure and sent a permanently failed notification to the DLQ while its dashboard row stayed visible. All six API specifications and seven live gateway response shapes were validated.

On 4 December 2026, GitHub Actions ran `python3 scripts/team_demo.py` from a fresh backend checkout with frontend release `v0.1.0`. Chrome signed in as ADMIN, submitted the synthetic approval case and opened the saved transaction in the ledger. Its decision was `APPROVE` and its reason was `LOW_RISK`. [Passing demo run](https://github.com/ml-fintech-lamport/fraud-backend/actions/runs/47365382487)
