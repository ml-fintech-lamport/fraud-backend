# Foundation status — updated 2027-01-01

**Local HTTP recovery check, 1 January 2027.** The packaged risk and transaction services ran against PostgreSQL 17 with fixture responses for auth, customer and ML. Each startup issued one read-only downstream health request. Delaying inference until after the client received `503 RISK_UNAVAILABLE` left a `RECEIVED` receipt. The scheduled worker moved it to `PENDING_REVIEW` before any client replay. There was one inference, one risk decision, one review case and one `transaction.evaluated` outbox event. A later replay returned the original decision. The effect of warm-up on first-request latency still needs a k3d measurement.

**Relay on k3d, 27 December 2026.** DevOps' `outbox-ha-20261227T144827Z-events.csv` records 60 distinct evaluation events from a normal risk pod-deletion test. Each had a publication timestamp and one matching audit row. Two events straddled the retrospectively selected second. Zero were pending throughout the entire deletion command. The trace verifies delivery to audit for this sample. Publisher identity, duplicate sends to RabbitMQ and forced-crash recovery remain unmeasured by this trace.

**Docker verification, 4 December 2026.** A clean GitHub runner started the Compose demo with console `v0.1.0`. An administrator submitted a synthetic payment in Chrome and opened the persisted transaction. [Passing browser check](https://github.com/ml-fintech-lamport/fraud-backend/actions/runs/47365382487)

**Backend verification, 1 December 2026.** [The delivery guide](BACKEND_DELIVERY.md) supersedes the November integration boundaries. The Java 21 reactor packages, the console builds, and real PostgreSQL/RabbitMQ plus the authenticated HTTP services exercised all three decisions, finalization, profile counters, audit access and history, notification read/alert deduplication, malformed-message DLQs and six read-only dumps. The optional SMTP channel recovered after a temporary failure and dead-lettered permanent failures. Trained-model acceptance awaits the ML team. The dated notes below describe earlier milestones.

**Simulator/console continuation, 2026-11-08:** The requested design now has a stdlib Python simulator, an independently verified ADMIN control API and a React console running locally at `http://localhost:5173`. Three Python checks, two session-race checks, production builds, an isolated gateway/control/review scenario and actual ADMIN/ANALYST browser login/navigation/logout pass. Synthetic fixtures were confined to tests. Real held-out data, known cases, trained model artifacts, business configuration and unsupported/excluded design features remain open. See [simulator/console status](SIMULATOR_CONSOLE.md).


**Review activation, 2026-11-08:** Root Compose now enables review-only publication/consumption and loads the durable queue/DLQ with the generated local account. The original broker node identity is retained across recreation. Three focused PostgreSQL relay checks pass, as does the root-wrapper package. A temporary normal-stack event reached `FINALIZED`; an older excluded event remained pending, and only fixture records were removed. The fresh isolated authenticated review scenario also passes with filtered delivery, retained review rows and unchanged evaluation replay; the normal apps were restored afterward. Published review retention remains disabled for future audit replay. Business thresholds/comment policy, ML artifacts and shared topology remain unfinished. See [review completion](REVIEW_COMPLETION_SLICE.md).


## Current continuation

The authenticated HTTP integration supersedes the historical pending-HTTP notes below: see [FinTech integration](FINTECH_INTEGRATION.md). A’s review consumer now implements atomic `FINALIZED`, durable early-event recovery and deduplication; six focused transaction checks pass against PostgreSQL/RabbitMQ. After the user started Docker, the rebuilt transaction image and isolated HTTP scenario also passed on PostgreSQL 17/RabbitMQ 4, including actual review FINALIZED and service outage recovery. See [review completion](REVIEW_COMPLETION_SLICE.md) for evidence, activation requirements and remaining shared-topology dependencies. The foundation sections below retain their original milestone evidence.

## Delivered

- Root Maven reactor for transaction-service, risk-management-service and the reusable `fraud-outbox` library, retaining the starter's Java 21 / Spring Boot 4.1.2 baseline.
- Separate transaction/risk Flyway schemas, including idempotency, review, versioned rules and outbox tables. Transaction V2 adds evaluation claim tokens/expiry. Risk V2 adds threshold snapshots and V3 adds the published-event retention index.
- Transaction evaluation application layer: validated inputs, canonical SHA-256 request identity, atomic receipt/key/claim storage, response/status persistence, replay and conflict handling. Expiring claims allow interrupted work to resume and fence stale completions. Customer/risk ports have test fixtures; real HTTP adapters, endpoints, JWT and review consumer are still pending. See [transaction slice](TRANSACTION_EVALUATION_SLICE.md).
- Health/readiness/Prometheus configuration, bounded pools and deny-by-default business routes. Shared JWT integration is pending.
- Pure risk engine: unavailable prediction → REVIEW/FALLBACK; high uncertainty wins over high probability; otherwise probability at or above its threshold blocks. Finite [0,1] inputs are required.
- Risk assessment application layer: read active database rules, call ML outside the write transaction, persist one decision per transaction ID, open a review case when required, and atomically create pending outbox events. Completed assessments replay without ML/rules lookup. Applied thresholds are snapshotted.
- Review application layer: role-protected reads, exclusive analyst claims, owner-only closure, duplicate-closure replay and atomic completion outbox writes. New closures require a configured comment allowlist pending C17; JWT/HTTP and transaction finalization are pending. See [review/rules slice](REVIEW_RULES_SLICE.md).
- Rule administration application layer: role-protected active/history reads, validated ADMIN updates, serialized version changes including initialization, unchanged-update no-op and atomic change outbox writes. No thresholds seeded; JWT/HTTP and shared publication are pending.
- Reusable transaction-bound outbox writer, `SKIP LOCKED` relay, persistent RabbitMQ JSON publication with confirms/mandatory returns, bounded published-only cleanup and metrics. Risk integrates an optional scheduled relay; shared publication and deletion remain disabled pending event/topology/retention agreements. B's producer integration is still pending.
- Bounded ML HTTP client matching the current FastAPI shell. Validates identity and response fields; transport/timeout/5xx failure supplies missing prediction, while unexpected statuses and invalid predictions stop without persistence. These error/envelope choices are provisional; see [risk slice](RISK_ASSESSMENT_SLICE.md).
- Resilience4j ML circuit with configurable count window, failure threshold, cooldown and bounded half-open probes. Open/rejected calls return missing prediction immediately; malformed contracts/interruption propagate. No automatic retries. Low-cardinality state/fallback metrics are exposed; defaults remain provisional until measured.
- FastAPI inference shell with validated request/response, startup adapter loading, ordered features, readiness, trace IDs and metrics. Concrete model/MLflow adapter remains pending the trained-artifact contract; absent model returns 503 without fabricating scores.
- Local Compose with isolated PostgreSQL database accounts, persistent database/broker volumes, service Dockerfiles and ignored randomly generated local credentials.
- READMEs, persistent ownership guidance in AGENTS.md, and updated project checklist. The unused demo/ starter was subsequently removed at the user’s request; the root Maven wrapper and active service modules are retained.
- `scripts/verify_local.sh` starts local PostgreSQL/RabbitMQ and supplies local credentials to the existing Java integration checks without printing them. Run with `bash`; set `JAVA_HOME` to JDK 21 if needed.

## Verification evidence

| Check | Result |
| --- | --- |
| Review/rules continuation, 2026-11-07 | PASS: root-wrapper Java 21 compilation/package, then four existing PostgreSQL checks (two review, two rules), zero failures/skips. Used isolated temporary PostgreSQL 16.15 because the Docker socket is unavailable in this session; temporary server stopped afterward. Prior Compose 17 evidence below remains historical. |
| Java verification, earlier 2026-11-07 | PASS: fifteen checks, zero skipped across module runs. Transaction's three checks passed in the root run; the final targeted run `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 bash scripts/verify_local.sh -pl services/risk-management-service -am` passes all twelve risk/outbox checks and packages the changed service. |
| ML circuit behavior | PASS: local HTTP 503 opens the circuit; calls during cooldown do not reach HTTP; controlled-clock probes reopen on failure and close on success; half-open concurrency is bounded; contract errors/interruption propagate; metrics reflect state and missing-prediction causes |
| Updated risk container | PASS: rebuilt/restarted image, readiness HTTP 200 / UP, and live Prometheus scrape exposes the closed circuit state and both zero-initialized fallback counters. Recovery transitions are exercised by the focused checks; no business HTTP endpoint exists yet. |
| ML `.venv/bin/python -m unittest discover -s tests -v` | PASS in the earlier foundation session: two tests for missing-model health/readiness and inference/schema/trace/metrics contract; Python code unchanged in this continuation |
| `docker compose --profile apps config --quiet` | PASS: environment substitution and Compose structure |
| PostgreSQL risk persistence | PASS on Compose PostgreSQL 17, 2026-11-07: concurrent/replayed assessment, threshold snapshots, rollback and fallback/approve/block writes in isolated schemas; earlier PostgreSQL 16.15 evidence retained below |
| All three Docker image builds and five-container local boot, 2026-11-07 | PASS: PostgreSQL/RabbitMQ healthy; transaction/risk readiness HTTP 200; ML liveness HTTP 200. ML readiness/prediction correctly HTTP 503 without model artifacts. This is service startup, not a complete payment flow. |
| Transaction persistence/claim recovery | PASS on PostgreSQL 17: canonical replay, conflicts, concurrent first submission, orphan prevention, receipt/completion rollback, risk-failure resumption, expiry and stale-worker fencing; downstream calls use fixtures |
| Flyway migrations / updated transaction container | PASS: transaction image rebuilt/restarted, readiness HTTP 200 / UP, V1/V2 recorded successful in its database. Risk V1–V3 also successful. No payment rows or transaction-test schemas left by verification. |
| Live broker outage/recovery, 2026-11-07 | PASS: stopped local RabbitMQ, committed a uniquely identified smoke outbox row, observed it pending plus failure metrics and HTTP 200 risk readiness, restarted RabbitMQ, received the same event ID and observed the published marker/backlog drain |
| Cleanup after outage demonstration | PASS: removed only the smoke event, exchange and queue; restored normal relay-disabled risk configuration. Local containers/volumes were left running/preserved after that check; their current state is unverified while the Docker socket is unavailable. |
| Real trained-model prediction | NOT RUN: no trained artifacts or agreed adapter supplied |

The repository currently has nineteen Java checks and two earlier Python checks. The review/rules application layer adds four checks, all verified in this continuation; the full nineteen-check suite was not rerun. The Docker/outbox verification reused ten Java checks; the transaction slice added three PostgreSQL checks, and the circuit slice adds two checks. The existing PostgreSQL fallback check now uses the real configured client behind an open circuit. PostgreSQL checks use isolated schemas; RabbitMQ checks use random topology and remove their own data. The live outage check used a temporary Compose override and one synthetic outbox row, not a payment endpoint or real trained prediction. It verified transport recovery; consumer deduplication/full process-crash recovery remain unfinished.

Earlier evidence (2026-11-06): six Java checks ran against temporary PostgreSQL 16.15 extracted under `/tmp`, and two Python checks passed. Docker was unavailable then. The 2026-11-07 Docker run supersedes that startup limitation and the earlier connection-refused RabbitMQ report.

The earlier FastAPI checks emitted an httpx TestClient deprecation notice. Python remains isolated in its ignored local virtual environment.

## Next implementation slice

1. Agree B's JWT/shared module, HTTP and customer lookup contracts; integrate authentication before exposing the implemented risk application layer.
2. Wire transaction customer/risk HTTP clients and evaluation/read APIs onto the implemented persistence layer; agree provisional customer/replay/claim policies. Expose the implemented review/rules services through authenticated APIs and measure the circuit's settings.
3. Agree event envelopes/topology and retention, deliver the implemented reusable relay to B, then wire consumers and review completion.
4. Agree and implement the ML artifact adapter; training remains the ML team's work.
5. Verify the complete payment flow once the transaction/risk HTTP APIs, authentication and customer integration exist.

Keep PROJECT_CHECKLIST.md items open where only scaffolding exists. Local broker has its bootstrap user/vhost; temporary test topology has been removed. Shared queues, permissions, DLQs and producer/consumer integration are still pending. No live end-to-end payment evaluation is claimed.
