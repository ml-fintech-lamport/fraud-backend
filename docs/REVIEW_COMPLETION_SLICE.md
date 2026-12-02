# Review completion — 2026-11-07

Transaction-service now consumes risk's `review.completed` v1 event and finalizes an admitted transaction. This implements A's review-consumer slice; C05/C10/shared broker and retention agreements remain open. Audit and notification remain excluded.

## State and recovery

- `PENDING_REVIEW` becomes `FINALIZED`, with a durable case ID, `APPROVED`/`REJECTED` outcome and review timestamp. Flyway V3 adds `transaction_reviews` and a review fingerprint on `processed_events` without changing previous migrations.
- Review metadata, the event-ID marker and the status change commit together. Concurrent duplicates serialize through database uniqueness/row locks. A duplicate event ID with different consumed business content is rejected. Equivalent completion under another event ID records that ID without replacing the first outcome; conflicting case IDs/outcomes are rejected.
- An event may arrive while the transaction is still `RECEIVED`, including after risk committed but its HTTP response was lost. The consumer durably stores it and acknowledges after commit. Evaluation completion takes the same transaction-row lock, sees the stored review and moves directly to `FINALIZED` when saving the original REVIEW response. No scheduler, replay loop or held HTTP transaction is needed. A `RECEIVED` transaction still needs its normal same-key evaluation retry after a lost response.
- An event for an unknown transaction is rejected: the implemented admission protocol commits the receipt before calling risk. Events for an `EVALUATED` transaction are also rejected. A subsequent non-REVIEW assessment conflicting with an early completion fails without overwriting either record. These are documented local policies, not a claim of cross-team agreement.
- `GET /api/v1/transactions` and `/{transactionId}` expose nullable `review: {caseId, finalDecision, reviewedAt}`. `assessment` and the evaluation replay response retain the original risk decision. An early stored review can be visible while status remains `RECEIVED`; evaluation must finish before it becomes `FINALIZED`. Analyst identity/comments are not copied into this table or read DTO.

## Consumer and delivery

The optional Spring AMQP container uses one consumer, prefetch one and AUTO acknowledgement after the transactional service returns. A crash between commit and acknowledgement may redeliver; the committed event marker prevents another transition. Full process-kill recovery has not been demonstrated.

The listener explicitly decodes the snake_case envelope without trusting sender Java class headers. It validates event UUID, type, integer schema version 1, timestamp, trace, transaction ID, positive integer case ID and final decision. Unknown fields are tolerated; bodies over 64 KiB and invalid contracts are rejected without requeue to the configured DLQ. Consumer MDC restores its prior trace context afterward.

Database/transaction failures leave the delivery unacknowledged and retry indefinitely, backing off from 1 second to 30 seconds by default. Each attempt starts a fresh transaction; no connection is held during the wait. Broker reconnection also uses capped backoff. Shutdown interrupts or ends retries and leaves unfinished delivery for requeue. Broker readiness is deliberately excluded from HTTP readiness: transaction evaluations can continue while review delivery is delayed.

## Topology and activation

`python3 scripts/init_local_env.py` merges the credential-free `infra/rabbitmq/review-definitions.json` with the existing local user's salted password hash and permissions into ignored `.secrets/rabbitmq/definitions.json`. Root Compose loads that file at broker startup through `infra/rabbitmq/rabbitmq.conf`, including on existing volumes. Including the account is necessary because [boot-time definition import suppresses automatic default-user creation](https://www.rabbitmq.com/docs/definitions). The host secrets directory is private; the mounted definitions file is readable by the container's RabbitMQ user. Never commit this generated file.

The local topology contains vhost `fraud`, durable topic exchanges `fraud.events`/`fraud.events.dlx`, queue `transaction-review.q`, its `review.completed` binding, and `transaction-review.dlq`. Applications never declare this topology. No audit/notification queues or routes are introduced; the wider shared-topology agreement remains open. Compose uses a stable `RABBITMQ_HOSTNAME` (default `rabbitmq`) so container recreation keeps the same broker data directory. For an existing installation, preserve its original hostname in `.env` before recreating the broker; this workspace preserves the original node identity. Do not change it casually: RabbitMQ stores data under its node name.

To import this subset manually into an already running broker without restarting it:

```bash
docker compose cp infra/rabbitmq/review-definitions.json rabbitmq:/tmp/review-definitions.json
docker compose exec -T rabbitmq rabbitmqctl import_definitions /tmp/review-definitions.json
```

Root Compose now defaults to `REVIEW_CONSUMER_ENABLED=true`, `OUTBOX_ENABLED=true` and `OUTBOX_ROUTING_KEYS=review.completed`. Both services wait for a healthy broker at startup. Direct application startup outside Compose still defaults to disabled publication/consumption. The queue and retry settings are `REVIEW_QUEUE`, `REVIEW_RETRY_INITIAL` and `REVIEW_RETRY_MAX` for direct application configuration. Root Compose supplies the broker host and existing local credentials; per-service broker accounts remain pending.

The reusable relay accepts an optional list of exact routing keys and filters in SQL before ordering, limiting and locking. Thus older pending assessment/rule events cannot block review delivery. Other events remain pending with their original IDs/payloads; the pending metric still includes them. An empty library filter retains unrestricted behavior for existing callers. Root Compose uses a nonempty review-only default even if its environment variable is blank. Do not widen the filter until the additional routes have their intended durable destinations. No catch-all holding queue is used, including in the updated HTTP verification.

Root Compose pins `OUTBOX_RETENTION_DAYS=0`, retaining published review rows for a future agreed audit replay. Broker publication today proves delivery to the review route only. Adding an audit binding later does not automatically replay previously published rows; that operational replay remains a separate task. B's imported publishers stay disabled.

To activate the local configuration after building images:

```bash
python3 scripts/init_local_env.py
docker compose --profile apps up -d --no-build rabbitmq risk-management-service transaction-service
```

Existing `.env` overrides of `OUTBOX_ENABLED=false` or `REVIEW_CONSUMER_ENABLED=false` must be changed to `true` to opt in. This activates event delivery, not missing business configuration: new evaluations still require decision thresholds, and new review closures require an agreed `REVIEW_ALLOWED_COMMENTS` policy. ML artifacts remain a separate handoff; no trained model or calibrated thresholds are supplied by this change.

Processed markers and early completions are not purged. Shared retention, operational DLQ replay, broker permissions and the full deployment topology remain pending. An operator replay must preserve event IDs after correcting the underlying issue; there is no automatic DLQ replay loop.

## Verification

**2026-11-08 activation verified:** Three PostgreSQL outbox checks passed without skips, including filtered publication past older excluded rows and later unrestricted backlog delivery. The root Maven wrapper packaged both A services and the library successfully. Docker's Maven build could not resolve Maven Central; the wrapper-built JARs were packaged into the existing service runtime images instead, and those exact images were used for both checks below.

- Normal stack: a uniquely identified synthetic PENDING_REVIEW transaction and review event traversed the active risk relay and RabbitMQ consumer to FINALIZED/APPROVED with a processed marker. An older unrouted fixture stayed pending. Only these synthetic records were removed afterward.
- Fresh isolated stack: `python3 scripts/verify_http_integration.py --review-only` passed actual login/JWT/roles, customer lookup, APPROVE/BLOCK/REVIEW, replay/conflict, analyst claim/closure, final review metadata and unchanged evaluation replay. The review row was published and retained; non-review rows stayed pending. This verifies generated-account bootstrap and review-only topology without a catch-all queue. The scenario removed its own containers and volumes.

The first isolated attempt exposed the missing boot-import account, which was fixed. A subsequent concurrent run exhausted the 1.8 GiB Docker VM and timed out; the successful run temporarily stopped the normal application containers, which were restored afterward. Existing normal databases were preserved. No outage-suite rerun or new process-kill demonstration is claimed.

**Docker verification also passed:** The rebuilt transaction image applied V3 on PostgreSQL 17 and consumed the actual risk relay’s review event through RabbitMQ 4. The full isolated HTTP scenario verified FINALIZED and unchanged assessment/replay, then ML fallback, customer/risk outage recovery and cached-token operation during auth downtime. It removed its own containers/volumes and preserved the existing root stack.

Six transaction checks passed without skips using the root Maven wrapper, isolated PostgreSQL 16.15 and RabbitMQ 3.12.1. Three existing evaluation checks were retained; three additions cover concurrent duplicate review delivery, atomic rollback, early completion/lost-response recovery, completion-versus-consumer races, original-response replay, final read metadata, real broker delivery, database failure/retry, duplicate publication, ignored sender type headers and malformed/conflicting-event DLQ delivery. Tests create and remove their own schemas/queues. The supplied topology also imported successfully into the isolated broker.

The Docker HTTP scenario bounds JVM memory in its test-only override, but simultaneous operation with normal applications still requires sufficient Docker memory. It enables the filtered risk relay and review consumer, loads isolated topology, waits for `FINALIZED` and verifies the original assessment/replay. Restart checks in the full scenario wait for recovery through transaction-service with bounded caller retries and a stable idempotency key before testing the next outage; Actuator readiness alone is insufficient to establish downstream-client recovery. Docker verification status is recorded in `docs/FINTECH_INTEGRATION.md` and the checklist.

Repeat focused checks against local Compose infrastructure:

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 bash scripts/verify_local.sh -pl services/transaction-service -am
```

The PostgreSQL checks require `TEST_TRANSACTION_DB_*`; the broker check additionally requires `TEST_RABBIT_*`. `verify_local.sh` supplies both without printing credentials. The full HTTP scenario is `python3 scripts/verify_http_integration.py` after building images.
