# transaction-service — Person A

Java 21, Spring Boot 4.1.3, port 8081, PostgreSQL database `transaction_db`. Build from the repository root using `./mvnw -pl services/transaction-service -am package`.

Authenticated evaluation/read APIs, real customer/risk HTTP clients, idempotency and review finalization are implemented. See the [HTTP integration contract](../../docs/FINTECH_INTEGRATION.md), [evaluation internals](../../docs/TRANSACTION_EVALUATION_SLICE.md) and [review-completion slice](../../docs/REVIEW_COMPLETION_SLICE.md).

| Variable | Value |
| --- | --- |
| `DB_URL` | Defaults to `jdbc:postgresql://localhost:5432/transaction_db`; Compose supplies its internal hostname |
| `DB_USER` / `DB_PASSWORD` | Required; use ignored `.env`/secret configuration |
| `JWT_PUBLIC_KEYS_DIR` | Trusted public-key directory; Compose mounts the local public keys |
| `SERVICE_CLIENT_SECRET` | Transaction SERVICE identity credential for downstream calls |
| `TRANSACTION_RECOVERY_ENABLED` | Defaults to `true`. Each replica can recover unfinished evaluations. |
| `TRANSACTION_RECOVERY_POLL_INTERVAL` | Defaults to `2s`. Each poll takes at most one receipt per replica. |
| `TRANSACTION_RECOVERY_RETRY_DELAY` | Defaults to `30s` from the last claim. An active lease must also expire or be released. |
| `REVIEW_CONSUMER_ENABLED` | Defaults to `false`; enable after provisioning the durable review queue/DLQ |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_VHOST` | Defaults: localhost, 5672, fraud; Compose supplies its broker host |
| `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | Required when the review consumer is enabled |

Readiness includes the database, not RabbitMQ. Liveness excludes dependencies. Actuator health and Prometheus endpoints must remain internal in deployment. Flyway owns schema changes; JPA validates instead of creating schema.

## Evaluation and review recovery

Before advertising readiness, transaction initializes Spring MVC and the evaluation JSON and validation metadata. Its risk client makes one read-only request to `/actuator/health/readiness` with a one-second budget. A failed warm-up leaves the existing readiness policy in effect.

- A completed matching key replays the original risk response without downstream calls. Canonical hashing normalizes amount formatting and feature order. Changed content or reuse of the transaction ID with another key conflicts.
- New admission requires a confirmed customer. The receipt, key and expiring claim commit before risk is called. Token fencing prevents a stale worker from overwriting a newer completion. Failure leaves a resumable `RECEIVED` receipt.
- After a lost risk response, a worker takes the oldest eligible receipt with `FOR UPDATE SKIP LOCKED`, then asks risk for the same transaction ID outside the database transaction. Risk returns its stored decision if one exists. This also covers receipts created before migration V4. A client can still replay the original key and body, or receive `409 IN_PROGRESS` while another worker holds the lease.
- Valid results save `EVALUATED` or `PENDING_REVIEW` together with the replay response. Risk owns decision logic and persisted-decision deduplication.
- Review events atomically persist outcome metadata and a processed marker, then move `PENDING_REVIEW` to `FINALIZED`. If an event arrives while `RECEIVED`, the durable outcome is applied when evaluation completes. Transaction reads expose `review` separately from the original `assessment`; replay never overwrites a later review status.
- V2 adds evaluation claims; V3 adds durable review metadata/fingerprints. Previous migrations remain unchanged. No marker/early-event cleanup is enabled before retention agreement.

The review-only topology file is not a complete shared broker setup. In particular, enabling the full risk outbox also requires destinations for its other event types. The consumer and publisher remain off by default in normal Compose; the isolated HTTP scenario enables them with test topology.

## Focused verification

From the root:

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 bash scripts/verify_local.sh -pl services/transaction-service -am
```

Six checks cover evaluation replay/concurrency/recovery and review atomicity/ordering, plus real RabbitMQ retry/deduplication/DLQ delivery. They use temporary schemas/queues and clean up their data. Manual execution requires `TEST_TRANSACTION_DB_*`; the broker check additionally requires `TEST_RABBIT_*`. Without those variables, the corresponding checks skip.

After building the root Compose images, `python3 scripts/verify_http_integration.py` exercises authenticated HTTP evaluation and review closure through the actual risk relay and transaction consumer in a separate Compose project with its own volumes.
