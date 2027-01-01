# Antifraud MLOps project checklist — Person A

**Organization handoff, 2 December 2026.** The backend delivery includes A's inference and simulator-control services and B's five Java services. The root Java 21 reactor packages successfully. The React console and its image release now have their own [frontend repository](https://github.com/ml-fintech-lamport/fraud-frontend). On 4 December, the isolated Compose demo passed browser login, synthetic payment submission and persisted transaction lookup on a clean runner. [Verification run](https://github.com/ml-fintech-lamport/fraud-backend/actions/runs/47365382487)

**Current handoff, 1 December 2026.** The user expanded the integration to all five B services. Auth/customer use A’s confirmed relay. Customer counts, audit, notifications, Alertmanager, broker routes, dedicated service accounts, six database backups, and an isolated synthetic demo are delivered. Start with [the backend handoff](docs/BACKEND_DELIVERY.md). Earlier dated entries preserve milestone history. Real model artifacts, validation, approved business settings and deployment acceptance still require their owners.

Created: 2026-11-06. This is the working checklist for future project sessions.

**Integration update, 2026-11-07:** The user authorized integrating the delivered gateway/auth/customer services in `backend_FinTech/` with A's services. Audit and notification are explicitly excluded from the root stack and gateway routes. Ownership is unchanged. The current implemented HTTP/auth contract is in [docs/FINTECH_INTEGRATION.md](docs/FINTECH_INTEGRATION.md); older foundation notes below describe their original milestone.


**Review-completion update, 2026-11-07:** A’s review consumer now handles atomic finalization, concurrent duplicates and early events. Six focused transaction checks and the full isolated Docker HTTP scenario pass, including actual risk relay → RabbitMQ → FINALIZED and service outage recovery. Update 2026-11-08: root Compose now provisions review-only topology and enables the filtered risk relay and transaction consumer. Normal-stack delivery to FINALIZED is verified; unrelated risk events stay pending and published review rows are retained for future audit replay. See [docs/REVIEW_COMPLETION_SLICE.md](docs/REVIEW_COMPLETION_SLICE.md).

**Simulator/console update, 2026-11-08:** The user authorized work from `Conception – Simulateur de transactions et console frontend.md`. The Python simulator, ADMIN control API and local React console are implemented; focused security/session tests, browser checks, builds and an isolated real-gateway scenario pass with synthetic test-only fixtures. Real held-out samples, known cases, trained artifacts, business policy and unsupported/excluded design features remain explicit in [docs/SIMULATOR_CONSOLE.md](docs/SIMULATOR_CONSOLE.md). Audit/notification remain excluded.

## 1. Permanent project context

**The user is Person A and owns `ml-service` (FastAPI inference) as well as transaction-service, risk-management-service and the outbox relay. The separate ML team owns model training, benchmarking and model/uncertainty validation.** Default our implementation work to Person A's scope. Track Person B, ML and infrastructure tasks as dependencies and team deliverables; do not silently assign them to A.

Initial request: only this checklist was created. On 2026-11-06 the user authorized starting implementation with few tests. The first foundation milestone is recorded in [docs/FOUNDATION_STATUS.md](docs/FOUNDATION_STATUS.md); unchecked tasks remain unfinished or unverified.

Sources:

- [Backend design](<Conception backend – Plateforme antifraude MLOps.md>) — overall architecture, transaction/risk services, ML interface and deployment.
- [Detailed Part B design](<Conception détaillée – partie B.md>) — updated ownership, five B services, shared mechanisms and 74 numbered rules.

Part B explicitly supersedes the initial design for B's services. Its ownership split takes precedence over the original five-student proposal, except that the user explicitly clarified on 2026-11-06 that `ml-service` belongs to A. This user clarification overrides the documents’ assignment of that service to the ML team. References in those files to a final design, work plan, implementation guides, sixteen ADRs and sample files are not supplied by these two documents; their missing details must not be treated as settled requirements.

### Ownership

| Owner | Scope | How we work with it |
| --- | --- | --- |
| **A — you** | `transaction-service` (8081, `transaction_db`), `risk-management-service` (8082, `risk_db`), FastAPI `ml-service` (8000, model in memory, no database), reusable outbox relay | Main implementation backlog below |
| A — indicated in Part B's closing section | Payment simulator | Plan under A; confirm the simulator deliverable when contracts are agreed |
| B | Gateway (8080; management 9090), auth (8084), customer (8083), audit (8085), notification (8086), `fraud-common-core` | Agree contracts, consume and validate handoffs |
| A/B — proposed, not agreed | A taking `fraud-common-web`; shared `fraud-test-support` | Resolve explicitly before assigning implementation |
| ML team — P2/P3 | Training, benchmarking, statistical validation, uncertainty-method selection/validation and trained artifacts/model publication | Supplies model, preprocessing, uncertainty estimator and metadata; A implements and operates their inference interface |
| P4 | Kubernetes, CI/CD, load tests and infrastructure; coordinate observability delivery | A supplies runnable services, Dockerfiles, configuration and probes |
| Owner to confirm | React dashboard and cross-team local setup/documentation | Original document proposes students 1/2; do not equate that automatically with the later A/B split |

### How to maintain this checklist

- Check `[x]` only when the result is implemented and verified; add a test, file, PR or demonstration reference.
- Keep blocked tasks unchecked and append `Blocked by: ...`.
- Record decisions in section 2 and eventually `CONTRATS.md`; never silently resolve a source contradiction.
- Sections 3–9 prioritize A; section 10 separates A’s ML service implementation from external ML-team handoffs. Other sections track team deliverables without transferring ownership to A.
- Additional engineering checks introduced here to close design gaps are identified as **proposed**. No calendar deadlines are inferred from references to weeks in missing plans.

## 2. Contracts and unresolved decisions — A + B + relevant owners

- [ ] C01 — Agree and record service ownership, simulator ownership and the proposed transfer of `fraud-common-web` to A.
- [x] C02 — A’s relay is integrated into B’s auth and customer services. Pending legacy rows and stable event identities survive the migration. Both producers delivered through RabbitMQ to audit.
- [ ] C03 — Decide whether to create `fraud-test-support` and assign ownership.
- [x] C04 — The public, internal, shared error and transaction OpenAPI documents are delivered in `contracts/http/`. The local app uses the camelCase error and pagination shapes in those files.
- [ ] C05 — Agree event JSON schemas and examples in `samples/events/`, including `schema_version`, nullable fallback values and the precise meaning of `type`. The implemented v1 schema and examples are now in `contracts/events/`. Cross-team sign-off remains open.
- [ ] C06 — Agree ML feature names/types/order, calibrated fraud probability, uncertainty semantics/range, response version and latency fields with the ML team. Keep the ML endpoint's snake_case distinct from public REST camelCase. **Integration:** Deterministic test-only adapter checks the live HTTP chain; it is not a trained artifact or ML-team contract agreement.
- [ ] C07 — Resolve customer outage semantics: initial design says unknown customer → `422`, but an unreachable customer service allows evaluation without a profile; Part B emphasizes mandatory existence lookup on the critical path. Define timeout versus confirmed-not-found behavior explicitly. **Implemented proposal, not agreement:** New admission requires confirmed existence; absence and outage are distinct application failures with no writes. See `docs/TRANSACTION_EVALUATION_SLICE.md`.
- [ ] C08 — Resolve replay ordering: the initial algorithm checks the customer before idempotency lookup. Decide whether a completed replay must still return its original response during a customer outage or later data change. **Implemented proposal, not agreement:** Replay and resumption of an admitted receipt bypass customer lookup.
- [ ] C09 — Specify the response for concurrent/in-progress duplicate submissions, including a duplicate `transactionId` submitted with a new idempotency key; preserve one risk decision. **Implemented proposal, not agreement:** Live claim → `IN_PROGRESS`; changed content or a new key for the same transaction → `CONFLICT`. HTTP codes/retry hints remain pending; expired claims may cause repeated risk calls, deduplicated by risk's persisted transaction ID.
- [ ] C10 — Define recovery when risk persisted a decision but transaction-service did not receive/save the response, and when `ReviewCompleted` arrives before the transaction reaches `PENDING_REVIEW` (**proposed race-condition checks**). **Partial:** Same-ID risk replay and local rollback/retry are covered at the application boundary; abandoned claims expire and stale tokens are fenced. Review ordering, durable early completion and atomic consumer deduplication are now implemented and verified; cross-team C10 agreement remains open. See `docs/REVIEW_COMPLETION_SLICE.md`.
- [ ] C11 — Define policy for ML `422`, malformed responses, out-of-range/non-finite scores and missing model versions; avoid silently treating invalid predictions as valid (**proposed contract checks**).
- [ ] C12 — Confirm `/api/v1/risk-decisions/**`: Part B lists this Gateway route, but the initial risk service does not define its endpoints. Specify methods, permissions and response or omit the route by agreement. **Integration:** The unused risk-decisions gateway route is omitted from this stack; no endpoint was invented.
- [ ] C13 — Agree internal service authentication and token propagation for transaction → customer/risk and risk → ML; keep `/internal/**` off the Gateway. **Integration:** Consumes B's actual RS256/issuer/audience/role contract. Transaction obtains cached SERVICE tokens for customer/risk; internal risk now accepts SERVICE rather than the earlier SYSTEM proposal. Gateway blocks internal routes. ML access/network-policy handoff remains open.
- [ ] C14 — Agree timeouts, retry budgets, circuit-breaker settings, page limits, payload limits and quotas; determine performance targets from measurements. **Implemented proposal, not agreement:** ML uses existing 500 ms connect / 1500 ms whole-response budgets, no automatic retry, and a configurable Resilience4j circuit (10-call window, minimum 5, 50% unavailable, 30 s open wait, 2 half-open probes). Settings remain unbenchmarked development defaults.
- [ ] C15 — Agree `OUTBOX_RETENTION_DAYS`, `PROCESSED_EVENTS_RETENTION_DAYS` and notification `RETENTION_DAYS`; processed-event retention must exceed the maximum possible replay delay.
- [ ] C16 — Resolve notification readiness: NOT-R15 says application + DB, while Part B's nonfunctional table also lists RabbitMQ; its webhook and reads are intended to work during broker downtime.
- [ ] C17 — Reconcile free-text review comments with the no-personal-data rule: comments are copied into audit, so define validation/redaction policy before publishing them (**proposed privacy check**). **Partial:** Review closure uses an explicit configured comment allowlist, empty by default, until the shared policy is agreed. This is not personal-data detection. See `docs/REVIEW_RULES_SLICE.md`.
- [ ] C18 — Assign React dashboard, local Compose, RabbitMQ definitions and shared documentation ownership; obtain referenced plans/ADRs if needed and document only agreed decisions.

## 3. Foundations — A, coordinated with B/P4

- [x] F01 — Establish build/module layout and agreed Java, Spring Boot and dependency versions; keep the reactive Gateway separate from servlet dependencies. **Evidence:** Root `pom.xml` and two service modules; Maven verify passed. ML uses its own Python runtime.
- [ ] F02 — Bootstrap A's two Spring Boot services with controllers, services, repositories, DTO validation, configuration and OpenAPI; bootstrap A's FastAPI inference service separately under section 10. **Integration:** A's evaluation/read and risk/review/rules controllers are wired; OpenAPI/shared DTO delivery remains pending.
- [x] F03 — Create separate PostgreSQL databases and application credentials for transaction/risk; use logical IDs rather than cross-database foreign keys or queries. **Evidence:** Compose PostgreSQL 17 initialized both databases/accounts; both containerized applications booted on 2026-11-07. See `infra/postgres/01-databases.sql`.
- [x] F04 — Create immutable Flyway migrations; use `ddl-auto=validate`, UTC/`Instant`, and `TIMESTAMPTZ` timestamps. **Evidence:** Transaction V1 and risk V1–V3 applied successfully on Compose PostgreSQL 17; service configuration validates schemas. Future business changes still require additive migrations.
- [ ] F05 — Consume the common error envelope (`timestamp`, `status`, `error`, `message`, `path`, `traceId`, `details`) and pagination envelope (`content`, `page`, `size`, `totalElements`, `totalPages`). **Integration:** A's service-local HTTP adapters use the delivered envelope fields; no unagreed shared-module transfer was made.
- [ ] F06 — Configure RS256 JWT verification offline with public keys selected by `kid`; enforce endpoint roles inside each service as well as at the Gateway.
- [ ] F07 — Validate/propagate `X-Trace-Id`, return it on errors, and include it in structured JSON logs and events; restore it in consumer logging context. **Integration:** Unified 64-character trace syntax, servlet MDC restoration, HTTP propagation and outbox traces are implemented. Structured JSON logging/consumer context remain pending.
- [ ] F08 — Externalize URLs, credentials and tuning values; provide local/k8s profiles and documented sample variables without secrets. Required secrets have no fallback defaults.
- [ ] F09 — Apply bounded database pools (Part B baseline: max/min 5, connection timeout 2 s), `open-in-view=false`, graceful shutdown, limited Actuator exposure and no stack traces in responses.
- [x] F10 — Supply Dockerfiles and startup/configuration instructions for A's services; integrate into the shared PostgreSQL/RabbitMQ Compose environment. **Evidence:** All three images built and containers booted on 2026-11-07; Java readiness and ML liveness respond 200. ML readiness correctly remains 503 without trained artifacts. B's services/shared broker topology are separate pending work.
- [ ] F11 — Use contract mocks for customer/ML and representative tokens/events to develop without waiting for other teams.

## 4. transaction-service — A

Source: backend design §8, plus shared contracts in Part B §7.

- [x] TX01 — Migrate `transactions` and `idempotency_keys`: unique business IDs and keys, request hash, stored response, amount as decimal, features as JSONB, timestamps and status. **Evidence:** Transaction V1/V2 applied against PostgreSQL 17; V2 adds evaluation claims. Application persistence/idempotency verified in `TransactionPersistenceTest`; HTTP integration remains pending.
- [ ] TX02 — Implement `POST /api/v1/transactions/evaluate`, restricted to `SYSTEM`.
- [ ] TX03 — Validate required IDs, positive amount, three-letter currency, timestamp and features; return structured `400` field errors. **Partial:** `EvaluationRequest` validates IDs, exact NUMERIC(19,4) amounts, currency, timestamp and finite features. Public DTO/error envelope and HTTP 400 mapping remain pending. **Integration:** Public bean validation supplies 400 field errors; domain/JSON validation supplies safe 400 envelopes. Exhaustive field-detail contract agreement remains open.
- [ ] TX04 — Call B's indexed `GET /api/v1/customers/{customerId}`; map confirmed absence to `422`, and implement the outage policy agreed in C07. **Integration:** Real SERVICE-authenticated indexed customer lookup distinguishes confirmed 404 (422) from unavailable/invalid lookup (503), without admission writes. C07 remains the documented implemented policy pending team agreement.
- [ ] TX05 — Keep risk-profile enrichment optional and independent of mandatory ML features.
- [ ] TX06 — Compute a stable request hash and replay the original stored response for the same key/content; changed content with the same key returns `409`. **Partial:** Canonical SHA-256, amount/feature-order normalization, replay without downstream calls and content/key conflicts verified against PostgreSQL. HTTP 409 mapping/C08 agreement remain pending. **Integration:** HTTP 200 replay and 409 changed-content conflicts are now wired; provisional C08 policy remains recorded.
- [x] TX07 — Persist `RECEIVED` and the idempotency record atomically before calling risk. **Evidence:** `TransactionStore.acquire` and PostgreSQL check verifying visible committed receipt/key before the risk adapter runs; forced key-write failure rolls back the receipt. HTTP adapters remain pending.
- [ ] TX08 — Handle simultaneous submissions with database uniqueness and the C09 policy; never create duplicate evaluations. **Partial:** Concurrent PostgreSQL checks verify one live claim, unique transaction/key and no orphan receipt. Expiring tokens fence late writers. C09 agreement remains open; expiry can cause repeated calls, so risk still owns persisted-decision deduplication. **Integration:** Live claims map to 409 with Retry-After; existing PostgreSQL concurrency checks remain the evidence. C09 agreement remains open.
- [ ] TX09 — Call `POST /internal/risk/assess` with authentication, correlation ID and a bounded timeout.
- [x] TX10 — Persist `EVALUATED` for APPROVE/BLOCK, or `PENDING_REVIEW` for REVIEW, together with the response used by future replays. **Evidence:** `TransactionStore.complete` and PostgreSQL checks for all decision statuses plus rollback on failed response persistence. Application boundary verified with risk fixtures; live HTTP payment flow remains pending.
- [ ] TX11 — A risk timeout returns `503` and preserves the `RECEIVED` receipt. Transaction now recovers eligible receipts in the background using the original key and the stored request. Manual replay and background recovery share a fenced lease. PostgreSQL checks cover competing workers, lost responses and replay with the original timestamp. Deployment and cold-start measurements on k3d remain open. [Service settings](services/transaction-service/README.md#evaluation-and-review-recovery)
- [ ] TX12 — Implement `GET /api/v1/transactions/{transactionId}` for `ANALYST`/`ADMIN`.
- [ ] TX13 — Implement paginated `GET /api/v1/transactions`, filtered by `status` and `customerId`, for `ANALYST`/`ADMIN`.
- [x] TX14 — Consume `review.completed` from `transaction-review.q`, deduplicate by event ID and atomically move the reviewed transaction to `FINALIZED`. **Evidence:** Configurable consumer, V3 migration, atomic PostgreSQL checks and real RabbitMQ delivery/duplicate/DLQ verification, plus actual risk-relay delivery and FINALIZED through the Docker HTTP scenario; normal-stack review delivery is now enabled and verified (2026-11-08); wider shared topology remains pending.
- [x] TX15 — Apply the implemented C10 recovery policy for redelivery, concurrency and event arrival before the local status update; add tracking migration. **Evidence:** V3 durable review metadata and common transaction-row locking; early event/lost-response resumption and concurrent completion checks pass. C10 team agreement and full process-kill demonstration remain open.
- [ ] TX16 — Verify `200`, `400`, `401`, `403`, `409`, `422`, Gateway `429`, and risk-unavailable `503` behavior with no unintended state changes.
- [ ] TX17 — Test replay, conflicting replay, simultaneous duplicates, retry after timeout and all valid transaction-state transitions against PostgreSQL. **Partial:** Three focused PostgreSQL checks pass for replay/conflicts, concurrency, receipt/completion rollback, risk-failure resumption and lease fencing. Actual HTTP timeouts and review-driven FINALIZED transition remain pending; replay after a test-only status change is verified. **Integration:** Real HTTP outages/replays are now covered by the isolated integration scenario; review-driven FINALIZED is now verified both at the PostgreSQL/RabbitMQ boundary and through the isolated Docker HTTP scenario; see the review-completion slice.

## 5. risk-management-service — A

Source: backend design §9. This service alone makes the business decision.

- [x] RK01 — Migrate `risk_decisions`, `review_cases`, `decision_rules` and `outbox_events`; enforce unique `transaction_id` for decisions/cases and unique rule versions. **Evidence:** V1–V3 applied in Compose PostgreSQL 17 and isolated `RiskPersistenceTest` schemas on 2026-11-07; container boot and persistence checks pass. V3 adds the published-event retention index.
- [ ] RK02 — Implement internal `POST /internal/risk/assess`, restricted to authenticated `SERVICE` (delivered auth contract; supersedes the initial SYSTEM proposal) and reachable only internally.
- [x] RK03 — Make assessment idempotent by `transaction_id`, including concurrent calls and retry after a lost response. **Evidence:** `RiskAssessmentService`/`RiskDecisionStore` and PostgreSQL concurrency/replay check in `RiskPersistenceTest`. Application layer only; authenticated HTTP endpoint remains RK02.
- [x] RK04 — Implement the ML HTTP client for `/predict`; map `probability`, `uncertainty`, `model_version`, `inference_ms` and the transaction identifier. **Evidence:** `HttpMlClient` and two local HTTP-server checks; matches the existing FastAPI shell. Trained-artifact and internal-auth handoffs remain open.
- [ ] RK05 — Apply the agreed feature/response validation and ML error policy from C06/C11.
- [x] RK06 — Configure Resilience4j timeout, circuit breaker and limited retries only where safe; test open, half-open and recovered states. **Evidence:** Core Resilience4j 2.4.0 wraps the existing bounded JDK HTTP client. Two focused circuit checks verify real HTTP 503 failures, open rejection, clock-driven failed/successful probes, half-open concurrency limit, ignored contract errors, interruption and metrics. Automatic retries remain zero to preserve the existing latency budget; C14 tuning/agreement is still open.
- [x] RK07 — Missing prediction from timeout/open circuit → `REVIEW`, reason `FALLBACK`, with absent probability/uncertainty rather than fabricated zeroes. **Evidence:** HTTP timeout/5xx checks and risk engine checks pass; PostgreSQL fallback/rollback check now uses the real configured circuit-wrapped client in OPEN state and verifies null scores/model/timing plus a review case.
- [x] RK08 — Evaluate uncertainty first: `uncertainty > uncertaintyThreshold` → `REVIEW`, reason `HIGH_UNCERTAINTY`, regardless of fraud probability. **Evidence:** Implemented in `DecisionEngine.java`; uncertainty-priority test passes.
- [x] RK09 — Otherwise, `probability >= probabilityThreshold` → `BLOCK`, reason `HIGH_PROBABILITY`; otherwise `APPROVE`, reason `LOW_RISK`. **Evidence:** Implemented in `DecisionEngine.java`; equality-boundary test passes.
- [x] RK10 — Read active thresholds from versioned database rules rather than hardcoding them; store model version, rule version, applicable thresholds or immutable rule reference, scores, reason and inference timing for reproducibility. **Evidence:** `RiskDecisionStore`, V2 threshold snapshots and PostgreSQL replay check after rule change. No initial production thresholds are seeded.
- [x] RK11 — Save decision, optional review case and corresponding outbox entries in one database transaction. **Evidence:** `RiskPersistenceTest` forces the second outbox insert to fail and verifies all decision/case/event writes roll back, then retries successfully.
- [x] RK12 — Risk publishes evaluation, block and review events through the confirmed outbox. The cross-service scenario verifies consumer results and redelivery.
- [x] RK13 — Test all decision branches, equality boundaries and the documented example (probability 0.47, uncertainty 0.31, uncertainty threshold 0.25 → REVIEW). **Evidence:** Two focused `DecisionEngineTest` methods pass, covering branches, boundaries, example and fallback.

### Human review — A

- [x] RV01 — Open exactly one `OPEN` case for each REVIEW, including FALLBACK. **Evidence:** `RiskDecisionStore` and PostgreSQL concurrency/fallback checks; claim/close APIs remain pending.
- [ ] RV02 — Implement paginated `GET /api/v1/review-cases?status=...` and `GET /api/v1/review-cases/{id}` for ANALYST/ADMIN. **Partial:** Method-authorized detail/status-filtered pagination verified in `ReviewPersistenceTest`; controllers/JWT/shared HTTP envelopes remain pending.
- [ ] RV03 — Implement `POST /api/v1/review-cases/{id}/claim`, ANALYST only, using the JWT subject as analyst identity. **Partial:** Claim uses authenticated application subject and row locking; verified JWT subject mapping and HTTP endpoint remain pending.
- [x] RV04 — Enforce atomic claiming: two analysts cannot both own a case; reject a claim owned by another analyst. **Evidence:** `ReviewCaseService.claim` and concurrent PostgreSQL check verify one owner, same-owner replay and rejection of another analyst.
- [ ] RV05 — Implement `PUT /api/v1/review-cases/{id}`: only the assigned analyst can close with `APPROVED` or `REJECTED` and a required comment. **Partial:** Owner-only closure, decision/comment validation and provisional comment allowlist verified at the application boundary; HTTP/JWT/C17 agreement remain pending.
- [x] RV06 — Persist `CLOSED`, final decision and closure time with `review.completed` in the same transaction; include `transaction_id`, `case_id`, analyst ID, final decision and permitted comment. **Evidence:** `ReviewPersistenceTest` verifies atomic closure/outbox rollback and completion payload. Review publication and the transaction consumer are now enabled locally; shared event agreement and downstream audit delivery remain pending.
- [ ] RV07 — Prevent repeated/concurrent closure from producing duplicate outcomes/events; agree response codes for invalid transitions. **Partial:** Concurrent/identical closures emit one event; changed decision/comment conflicts. Shared HTTP response codes remain pending. **Integration:** Identical closures return 200; conflicting content/state returns 409, wrong owner 403, missing case 404; shared response-contract agreement remains open.
- [ ] RV08 — Verify ADMIN can inspect cases but cannot claim or close; verify a different analyst cannot close another analyst's case. **Partial:** Actual Spring method-security proxies verify ADMIN read-only access (including dual-role users), SYSTEM rejection and analyst ownership. Signed-JWT/HTTP checks remain pending.

### Decision rules — A

- [ ] RU01 — Implement `GET /api/v1/decision-rules` for ANALYST/ADMIN, with active rules and history as specified in the agreed API. **Partial:** Method-authorized active/history snapshot and bounded pagination verified; agreed HTTP endpoint/envelope remain pending.
- [ ] RU02 — Implement `PUT /api/v1/decision-rules` for ADMIN only; validate both thresholds against the agreed score domain. **Partial:** ADMIN-only application updates and required finite [0,1] thresholds verified; JWT/HTTP and score-contract agreement remain pending.
- [x] RU03 — Create a new immutable version, retain historical versions, and atomically switch the active version; handle concurrent updates. **Evidence:** `DecisionRulesPersistenceTest` verifies concurrent initialization, sequential versions, one active version, unchanged-update no-op and rollback on outbox failure.
- [ ] RU04 — Publish `rules.changed` through the same transaction's outbox, with version, old/new thresholds and author from JWT `sub`. **Partial:** Atomic `rules.changed` outbox writes include old/new thresholds and application principal; verified JWT mapping, C05 payload agreement and shared publication remain pending. **Integration:** Author now comes from verified JWT sub. Shared event publication is still disabled.
- [ ] RU05 — Agree initial threshold values with ML using calibration/coverage evidence; retain a clearly identified demo configuration while awaiting that evidence.
- [ ] RU06 — Test unauthorized changes, invalid thresholds, concurrent updates and reproduction of old decisions after a rules change. **Partial:** Two PostgreSQL checks verify method authorization, invalid thresholds, concurrent changes, rollback and unchanged historical assessment replay. JWT/HTTP authorization checks remain pending. **Integration:** Actual HTTP ADMIN authorization is added to the existing PostgreSQL concurrency/history checks; score/calibration agreement remains external.

## 6. Shared outbox relay — A; auth/customer integration — B

Source: Part B §7. Although initially recommended, the detailed design requires outbox publication for its producers.

- [ ] OB01 — Define reusable writer/relay interfaces and compatible schema for risk, auth and customer databases; each service accesses only its own database. **Partial:** `libraries/fraud-outbox` supplies writer, publisher interface, relay and copyable schema; risk integration is verified. Auth/customer schema compatibility and handoff remain subject to B's integration.
- [x] OB02 — Store `id`, unique `event_id`, routing key, complete JSONB event envelope, creation time and nullable publication time; index pending rows. **Evidence:** Library schema, risk V1/V3 and PostgreSQL outbox checks pass on 2026-11-07.
- [x] OB03 — Require an existing business transaction for `OutboxWriter.write`; fail when called outside one. **Evidence:** Writer checks transaction participation; `OutboxPersistenceTest` verifies rejection outside a transaction and rollback with business writes.
- [ ] OB04 — Write `event_id`, `type`, `schema_version`, `occurred_at`, `trace_id` and payload using the agreed snake_case contract; preserve the same event ID on retries. **Partial:** Envelope and stable retry identity implemented/verified; C05 type/payload agreement remains open.
- [x] OB05 — Poll pending batches using `FOR UPDATE SKIP LOCKED` so multiple replicas can relay safely. **Evidence:** Competing-relay PostgreSQL check verifies distinct row claims and only confirmed rows marked published.
- [x] OB06 — Publish to `fraud.events`, wait for broker confirmation, and only then mark published; retain unconfirmed records for retry. **Evidence:** Configurable exchange defaults to `fraud.events`; real RabbitMQ confirms and scheduled risk publication pass using isolated test topology. Live broker stop/restart retains and then drains a committed event. Shared topology is not provisioned yet.
- [x] OB07 — **Proposed reliability check:** handle unroutable messages explicitly so broker acceptance does not silently masquerade as delivery to a configured queue. **Evidence:** `RabbitConfirmedPublisherTest` verifies mandatory returns count as failure even with broker ACK, then succeeds after binding repair.
- [x] OB08 — Demonstrate rollback leaves neither business data nor event, and broker downtime accumulates pending events without losing committed work. **Evidence:** PostgreSQL rollback checks plus 2026-11-07 container smoke: stopped RabbitMQ, inserted a committed test outbox event, observed pending row/failure metrics and healthy risk readiness, restarted broker and verified the same event ID delivered and marked published. Only smoke data/topology were removed afterward.
- [ ] OB09 — Demonstrate crash after publication but before marking can redeliver; consumers remain idempotent. Do not promise exactly-once delivery or global ordering. **Partial:** PostgreSQL check simulates marker-write failure after publication and verifies identical event redelivery; at-least-once limits documented. A’s review-consumer deduplication and duplicate broker delivery are verified; full process-crash demonstration and other consumers remain pending.
- [ ] OB10 — Purge only published entries older than agreed retention; never purge pending entries. **Partial:** Published-only bounded cleanup and preservation of old pending rows verified in PostgreSQL. Deletion defaults to off until C15 retention is agreed.
- [x] OB11 — Expose `outbox_pending_events` and `outbox_publish_failures_total`; document scheduling, batch size, retention and failure behavior. **Evidence:** Library README, risk configuration and tests; metrics observed through container Prometheus endpoint during live broker downtime.
- [ ] OB12 — Deliver relay usage/migrations/tests to B; validate its integration in auth/customer without taking ownership of their business logic. **Partial:** Integration README, copyable schema and focused checks prepared in `libraries/fraud-outbox`; B's integration remains pending. **Integration finding:** Delivered auth/customer outbox schemas differ from this library; they are retained with their relays disabled. No incompatible automatic relay replacement was made.

## 7. Messaging and shared modules — A + B + P4

- [ ] MQ01 — Deliver one RabbitMQ `definitions.json` for local and cluster use: vhost `fraud`, durable topic exchange `fraud.events`, dead-letter exchange `fraud.events.dlx`, queues and bindings. **Partial:** Credential-free `infra/rabbitmq/review-definitions.json` provisions only A’s review queue/DLQ; isolated import verified. Full shared topology remains pending.
- [ ] MQ02 — Bind `transaction.evaluated` to `audit.q` and `customer-profile.q`; bind `transaction.blocked`/`transaction.review` to `notification.q`.
- [ ] MQ03 — Bind `review.completed` to `audit.q` and `transaction-review.q`; bind `rules.changed`, `user.created`, `user.status_changed`, `customer.created`, `customer.updated` to audit.
- [ ] MQ04 — Configure per-queue dead-letter queues and controlled replay; preserve original event IDs during replay.
- [ ] MQ05 — Use per-service accounts and least privileges: `svc-risk` publishes transaction/review/rules events; `svc-transaction` consumes only `transaction-review.q`; remove `guest`.
- [ ] MQ06 — Disable automatic topology declaration in applications; distribute definitions containing password hashes as a Secret rather than committing credentials.
- [ ] MQ07 — Deduplicate consumption atomically with business writes; acknowledge only after commit. Cover concurrent delivery, not just sequential duplicates. **Partial:** A’s review consumer implements this and passes concurrent PostgreSQL/real broker checks. Other consumers remain their owners’ work.
- [ ] MQ08 — Apply classified errors: bad data → immediate DLQ; infrastructure failure → unlimited retries with capped backoff; external delivery failure → bounded retries then DLQ. A’s review consumer now rejects invalid/state-conflicting events to its DLQ and retries database failures indefinitely with capped backoff; shared agreement remains pending.
- [ ] MQ09 — Deserialize using listener parameter types rather than sender Java class headers; tolerate unknown fields and keep event snake_case separate from REST camelCase.
- [ ] MQ10 — Validate event fields against B's audit allowlists and notification/customer needs; exclude names, emails, credentials and raw feature payloads.
- [ ] CM01 — B: deliver framework-neutral `fraud-common-core` errors, event envelope, roles, routing constants and page response.
- [ ] CM02 — Confirmed common-web owner: deliver servlet tracing/errors/JWT support, outbox integration, JSON converter, consumer error policy and shared settings; never load servlet components into Gateway.
- [ ] CM03 — If agreed, deliver `fraud-test-support` with PostgreSQL/RabbitMQ Testcontainers, signed test JWTs and sample-event loaders.

## 8. Payment simulator — local implementation authorized; real ML data pending

The new simulator/frontend design supplies the implementation plan. The user authorized implementing it locally on 2026-11-08. External ML data/model delivery, audit and infrastructure ownership are unchanged. See `simulator/README.md` and `docs/SIMULATOR_CONSOLE.md`.

- [x] SIM01 — Log in using the seeded SYSTEM account and renew credentials before expiration; never submit real payment operations. **Evidence:** Shared `PlatformClient`, serialized login/one 401 retry, and actual gateway-backed SYSTEM submission through the control API; only simulated evaluation requests are sent.
- [x] SIM02 — Submit valid transactions through the Gateway using seeded customer IDs and stable idempotency keys. **Evidence:** Manual SAMPLE and automatic run verified in `verify_http_integration.py --review-only --console`; repeated evaluation returns the same decision. Stdlib customer seeder preserves existing records.
- [ ] SIM03 — Provide reproducible APPROVE, BLOCK, uncertainty REVIEW and ML-outage FALLBACK scenarios using agreed mock/demo inputs. **Partial:** Scenario schedules, phase notices, known-case machinery and test-only transport fixtures exist. Real ML-team rows, known cases, calibrated thresholds and the complete real-data demo remain pending. ML stop/restart is an external operator action.
- [ ] SIM04 — Replay the same payload/key, conflict the payload, submit invalid requests and exercise retries after risk-service outages. **Partial:** Stable-key replay is verified through the real gateway; server-side conflict/invalid-case recipes are implemented. Wider CLI outage acceptance remains open; 429/503 are counted rather than blindly retried.
- [x] SIM05 — Display transaction ID, decision, reason and trace ID without logging secrets or sensitive features. **Evidence:** Explicit result allowlist, browser result cards and focused label/credential-secrecy check. Dry-run intentionally prints outgoing numeric requests as specified; labels/credentials are excluded.
- [x] SIM06 — Supply configuration and run instructions; keep P4's k6 load-testing suite a separate team deliverable. **Evidence:** `simulator/README.md`, service/frontend READMEs, optional Compose console profile and `docs/SIMULATOR_CONSOLE.md`.

## 9. Integration and acceptance — A leads checks of A's behavior

- [ ] E01 — Prove SYSTEM → Gateway → transaction → risk → ML → synchronous decision, first with mocks and then with A’s ML service loading the ML team’s artifacts.
- [ ] E02 — APPROVE produces EVALUATED, one audit entry and a customer transaction increment, without a BLOCK/REVIEW notification.
- [ ] E03 — BLOCK produces EVALUATED, one audit entry, one BLOCK notification and a customer alert increment.
- [ ] E04 — High uncertainty produces PENDING_REVIEW, an OPEN case, audit and REVIEW notification with `case_id`.
- [ ] E05 — Analyst claim/close publishes one completion; transaction becomes FINALIZED and audit shows the human decision in chronological order.
- [ ] E06 — ML timeout/outage produces `200` REVIEW/FALLBACK; risk-service outage produces `503` with recoverable RECEIVED state.
- [ ] E07 — Stop audit/notification and confirm synchronous decisions continue; restart and confirm backlog consumption without duplicate business effects.
- [ ] E08 — Stop RabbitMQ and confirm committed outbox events survive; restart and confirm pending counts drain to zero.
- [ ] E09 — Stop a consumer database, then recover it: no lost events. Send malformed events: DLQ without endless data-error retries.
- [ ] E10 — Verify customer reads still work while RabbitMQ is down, and the agreed transaction behavior when customer-service itself is down.
- [ ] E11 — Verify existing JWTs remain usable while auth is down; test missing/expired/wrong-role tokens and blocked internal routes.
- [ ] E12 — Follow one trace ID through HTTP calls, outbox, RabbitMQ and audit logs; inspect logs/events for sensitive-data leaks.
- [ ] E13 — Verify a rules update is audited and future decisions use the new version while older decisions remain explainable.
- [ ] E14 — Verify the agreed recovery path for lost responses, reordered completion events and concurrent review actions.
- [ ] E15 — Run appropriate unit, web/security and PostgreSQL/RabbitMQ integration tests; attach results to completed tasks.

## 10. ML service — A; trained model and research — ML team

**You implement the inference service, not model training.** The ML team supplies validated artifacts and their usage contract. A loads and serves those artifacts, applies the supplied preprocessing/uncertainty estimator, and integrates inference into the backend. Risk-management-service remains the sole owner of APPROVE/BLOCK/REVIEW decisions.

### External ML-team handoffs

- [ ] ML01 — ML team delivers benchmark and statistical-validation results, chosen trained model and preprocessing/scaler artifacts.
- [ ] ML02 — ML team selects and validates uncertainty estimation, explains its [0,1] meaning, and provides calibration/conformal-coverage evidence for thresholds.
- [ ] ML03 — ML team publishes the selected version in MLflow Registry with the `champion` alias and reproducible metadata; agree artifact access, compatible runtime dependencies and example inputs/expected outputs with A.

### Inference implementation and integration — A

- [ ] ML04 — A implements FastAPI `POST /predict` with schema validation (`422` for incompatible features), calibrated fraud probability, uncertainty, model version and inference time using the ML team's supplied artifacts.
- [ ] ML05 — A loads model, preprocessing and uncertainty estimator in memory at startup; exposes `/health`, model-dependent `/ready` and `/metrics`. Keep readiness false when loading fails.
- [ ] ML06 — A supplies inference/error/uncertainty metrics, Dockerfile, dependency configuration, service README and example requests/responses.
- [ ] ML07 — A validates risk-service's client against A's inference service and agrees score/threshold semantics with the ML team; training and statistical validation remain external.
- [ ] ML08 — A + ML team + P4 demonstrate coordinated champion promotion, rolling replacement after readiness and rollback of both alias and deployment: ML supplies the approved version, A handles loading/serving, P4 handles cluster rollout.
- [ ] ML09 — A validates feature names, types and order against the training schema and applies the supplied preprocessing consistently; do not refit preprocessing or retrain models inside the service.
- [ ] ML10 — A returns the agreed snake_case fields: `transaction_id`, `prediction`, `probability`, `uncertainty`, `model_version`, `inference_ms`; verify scores and version against the supplied reference examples.
- [ ] ML11 — A keeps the service internal on port 8000, stateless apart from in-memory artifacts, with no customer database or business decision thresholds; coordinate access controls with P4.
- [ ] ML12 — A tests valid inference, invalid features, artifact-load failure, readiness transitions and agreed error handling; verify risk-service FALLBACK behavior when inference is unavailable.
- [ ] ML13 — A externalizes registry/artifact connection settings and required secrets, propagates trace IDs, and avoids logging complete feature vectors or credentials.

## 11. Infrastructure, observability and delivery — P4, with service owners

- [ ] INF01 — Deliver Docker Compose for PostgreSQL's six isolated databases, RabbitMQ and participating services; provide seeds and documented startup order.
- [ ] INF02 — Deploy Gateway and seven services (including ML) with at least two application replicas each; use internal Services except the HTTPS Gateway Ingress.
- [ ] INF03 — Deploy PostgreSQL and RabbitMQ as single-instance stateful components with persistent volumes; document these remaining single points of failure.
- [ ] INF04 — Set ConfigMaps, Secrets, resource requests/limits and graceful RollingUpdate configuration for every workload.
- [ ] INF05 — Configure CPU HPA for Gateway, transaction, risk and ML; keep auth/customer/audit/notification at their planned fixed replica counts.
- [ ] INF06 — Configure liveness without external dependencies and readiness for dependencies actually needed to serve requests: risk DB, ML loaded model, customer app+DB without RabbitMQ; resolve C16.
- [ ] INF07 — Apply NetworkPolicies for risk-only ML access, service-owned databases and Alertmanager-only webhook access; isolate management endpoints.
- [ ] INF08 — Configure Gateway availability/PodDisruptionBudget, CORS allowlist and private management port; exercise load balancing and pod deletion.
- [ ] INF09 — Deliver Prometheus scraping (`/actuator/prometheus`, ML `/metrics`) and Grafana dashboards for rate, latency, errors, CPU, memory and service health.
- [ ] INF10 — Expose decision counts by type/reason, open reviews, inference duration/uncertainty, circuit-breaker state/fallbacks, outbox backlog/failures, audit lag, queue/DLQ depth and DB connections. **Partial A evidence:** Outbox metrics plus `risk_ml_circuit_state` and `risk_ml_fallbacks_total` implemented/checked. ML fallback counters count client outcomes, not committed decisions. Remaining application/team metrics and dashboards are pending.
- [ ] INF11 — Configure alerts for the documented error >5%, latency >2 s and CPU >80% thresholds; define measurement windows. Track DB connections below 80% and empty DLQs in normal operation.
- [ ] INF12 — Connect Alertmanager to B's protected `/internal/alerts` webhook; verify duplicate/resolved alert handling.
- [ ] INF13 — Measure a k6 baseline on a documented machine; establish p50/p95 and audit-lag objectives from that evidence, then run normal/high-load and failure scenarios.
- [ ] INF14 — Demonstrate HPA, kill/restart application pods, rolling update and `kubectl rollout undo`; record recovery behavior and remaining infrastructure limits.
- [ ] INF15 — Deliver CI builds, appropriate automated tests, contract checks, image builds, secret scanning and deployment/migration steps.
- [ ] INF16 — Run audit migrations with an owner-only job; application pods use restricted DB credentials. Keep all migrations additive or explicitly staged for compatibility.
- [ ] INF17 — Make B's numbered-rule test traceability enforceable in CI when agreed; retain meaningful assertions beyond merely matching rule IDs.

## 12. React console — local implementation authorized; team handoff remains

- [x] UI01 — Implement login/logout, role-aware navigation and serialized refresh calls to prevent legitimate refresh-token reuse races. **Evidence:** React memory-only sessions, two focused refresh/logout-race checks and browser ADMIN/ANALYST route checks. HttpOnly refresh-cookie migration remains a separate backend contract change.
- [x] UI02 — Show paginated transactions/details, review queue/details, analyst claiming and closure with mandatory comment. **Evidence:** React pages wired to existing APIs, successful production build, browser navigation and existing real-gateway review acceptance. Real comment allowlist is still required for new local review closures.
- [x] UI03 — Show decision rules/history; allow ADMIN edits and ANALYST read-only access. **Evidence:** Role-aware rules/history screen, confirmed updates, existing service-side authorization and production build.
- [ ] UI04 — Show notifications, unread count, read marking and links from REVIEW notifications to cases; render messages as text, never HTML.
- [ ] UI05 — Provide ADMIN audit/history and the required user/customer administration views, with access enforced by backend roles. **Partial:** ADMIN customer lookup/status changes are implemented. Audit stays excluded, and user-administration UI is not included in this design implementation.
- [ ] UI06 — Display errors/trace IDs and pending/final statuses consistently; validate behavior with the agreed API contracts. **Partial:** Common error/trace and pending/final states implemented, TypeScript build and browser checks pass. Shared generated Java API types, unsupported filters/customer views and formal team contract agreement remain open.

## 13. Documentation, final demonstration and ongoing completion

- [ ] DOC01 — Write the missing detailed A design for transaction, risk, ML inference service, outbox and simulator; align diagrams with implementation.
- [ ] DOC02 — Materialize agreed `CONTRATS.md`, OpenAPI, `samples/events/`, `docs/rules.md` and architecture decisions; obtain/identify the referenced sixteen ADRs before claiming they are complete.
- [ ] DOC03 — Document each service's ports, variables, secrets, health endpoints, startup, migrations, API roles and troubleshooting in its README.
- [ ] DOC04 — Document the required rationale: external payment system, sole risk decision owner, uncertainty before probability, synchronous decision/asynchronous side effects, separate databases and versioned decisions.
- [ ] DOC05 — Document limits: single-instance DB/broker, per-replica Gateway quotas, access tokens valid until expiry after disable/logout, monotonically increasing customer risk, no customer deletion, no audit purge or audit-read logging.
- [ ] DOC06 — Document bounded email-delivery guarantees and optional MailHog channel, shared notification read state, retention/replay policies and any accepted design deviations.
- [ ] DOC07 — Prepare repeatable demo evidence for decisions, analyst review, replay, ML fallback, backlog recovery, security, scaling and deployment rollback.
- [ ] DOC08 — Before marking a service complete, verify its tests, generated OpenAPI, event samples, configuration documentation, diagrams and recorded limitations agree.
- [ ] DOC09 — At the end of each work session, update completed IDs with evidence and record blockers/next tasks below; retain Person A/ML-team separation.

### Current implementation progress

- Foundation created: root Maven build, A's three service directories, initial SQL migrations, local Compose, Dockerfiles and service documentation.
- Transaction application layer now validates input, hashes canonical content, atomically stores receipt/key/claim, persists decisions and replays completed responses. Database claims recover abandoned work and fence stale workers. Three PostgreSQL checks pass; real customer/risk HTTP clients, endpoints, JWT and review consumer remain pending. See `docs/TRANSACTION_EVALUATION_SLICE.md` for provisional policies.
- Risk application layer persists decisions with database rules/threshold snapshots, bounded ML calls with circuit protection/recovery, replay handling, review cases and atomic writes through the reusable outbox library. Review ownership/closure and versioned rule administration are implemented and verified at the application boundary. Optional scheduled broker publication is verified. Business HTTP APIs, JWT integration and measured production tuning remain open.
- ML inference shell implements `/predict`, `/health`, `/ready` and `/metrics` through a proposed adapter contract. Actual model loading/MLflow integration remains blocked on artifact handoff; no training work is assigned to A.
- Checks kept focused: the current repository has nineteen Java checks. The four review/rules checks pass without skips against isolated PostgreSQL 16.15 in the latest continuation; Docker is currently unavailable. Earlier evidence: fifteen Java checks pass with zero skips across the transaction run and risk/outbox rerun on 2026-11-07, including two new circuit checks. All three images built and five containers ran in that earlier verification; transaction V1/V2 and risk V1–V3 migrations are verified. Java readiness/ML liveness were healthy; ML readiness correctly stays 503 without artifacts. A real broker stop/restart verifies pending-event retention, failure metrics and delivery after recovery. The earlier two Python checks remain unchanged. `scripts/verify_local.sh` supplies each service's own database credentials for repeatable integration checks.
- Provisional C05/C09/C11/C14 choices and the remaining integration boundary are recorded in [docs/RISK_ASSESSMENT_SLICE.md](docs/RISK_ASSESSMENT_SLICE.md); no shared contract is marked agreed.
- Detailed evidence and next slice: [foundation status](docs/FOUNDATION_STATUS.md).

### Session log

| Date | Completed work / evidence | Blockers | Next work |
| --- | --- | --- | --- |
| 2026-11-06 | Read the two design documents and created this checklist only | Contract decisions in section 2 remain open; implementation status not assessed | Agree contracts and begin A's foundations when requested |
| 2026-11-06 | User clarified: A owns the ML inference service; training and model validation remain with the ML team. Updated ownership and ML backlog. | Artifact/feature contract still to agree with ML team | Implement only when requested; use this corrected ownership in future sessions |
| 2026-11-06 | Started A’s service foundations, risk engine and ML inference shell; four focused tests pass and Java builds succeed | Docker daemon unavailable; JWT/customer and trained-artifact contracts pending | Implement authenticated persistence and the decision path with outbox |
| 2026-11-06 | Continued with risk assessment application layer, ML HTTP client, V2 threshold snapshots, review creation and atomic outbox writes. Root Maven verify passes all six Java checks, including real PostgreSQL concurrency/rollback checks; Compose configuration validates. | HTTP/JWT/customer/event agreements, circuit breaker, relay and trained artifacts remain pending; no full payment flow claimed | Agree/expose authenticated assessment API, implement transaction idempotency/customer integration, then reusable relay |
| 2026-11-07 | Verified the existing reusable outbox implementation against Docker PostgreSQL/RabbitMQ: ten Java checks pass, zero skips; three images build; five containers boot; migrations and health endpoints checked. Live broker outage/recovery preserves and delivers the same event ID. Added repeatable local verification script and reconciled checklist/READMEs with code. | HTTP/JWT/customer/event/retention agreements, circuit breaker, review/rules APIs, B's relay integration and trained artifacts remain open; no complete payment flow claimed | Implement transaction persistence/idempotency and authenticated assessment integration; agree shared event topology and B handoff |
| 2026-11-07 | Implemented transaction evaluation internals: canonical hashing, atomic receipt/response persistence, replay/conflict handling, expiring claims and stale-worker fencing. Added three meaningful PostgreSQL checks; root Maven verification passes all thirteen Java checks with zero skips. | Customer/risk adapters are ports with test fixtures; HTTP/JWT integration and C07/C08/C09 agreements remain open. Review consumer/order recovery and real model artifacts are still pending. | Wire authenticated customer/risk clients and evaluation APIs after contracts; implement review completion recovery |
| 2026-11-07 | Added configurable Resilience4j ML circuit, bounded half-open recovery and state/fallback metrics. Two new circuit checks pass; existing PostgreSQL fallback check now exercises the configured client. All fifteen Java checks pass across module runs with zero skips. | Production settings remain provisional; authentication/HTTP integration, review/rules workflows, consumer recovery and trained artifacts still pending. | Wire authenticated transaction/risk HTTP flow and implement review/rules workflows |
| 2026-11-07 | Completed verification/documentation of the existing review/rules application services: four PostgreSQL 16.15 checks pass with no skips, Java 21 package succeeds, and Compose configuration validates. Added missing rules page-limit forwarding. | Docker socket unavailable in this session; prior Compose results remain historical. JWT/HTTP, C05/C17 agreements, review consumer and trained artifacts remain pending. | Agree B's authentication/shared contracts, then expose assessment/review/rules APIs and wire transaction HTTP adapters |
| 2026-11-07 | Implemented A’s review-completion consumer, V3 migration, durable early-event recovery, atomic deduplication/finalization and review outcome reads. Six transaction checks pass on isolated PostgreSQL 16.15/RabbitMQ 3.12.1. Rebuilt transaction image and full Docker HTTP scenario pass on PostgreSQL 17/RabbitMQ 4: actual review FINALIZED, unchanged replay, outage recovery and cached-token behavior. Test containers/volumes cleaned; root stack preserved. | Shared event/topology/retention agreements, full process-kill demonstration and real model artifacts remain open. Consumer/relay remain opt-in. | Agree shared event routes and broker permissions before normal-stack activation; obtain the ML-team artifact contract for the inference adapter. |
| 2026-11-08 | Enabled review-only delivery in root Compose: exact routing-key filter before batch selection, boot-loaded queue/DLQ plus generated local-account definitions, stable broker hostname, retained published records. Three PostgreSQL outbox checks pass with no skips; root-wrapper package succeeds. Normal-stack synthetic delivery reaches FINALIZED while the older excluded event stays pending; fixture rows removed. The fresh isolated authenticated review scenario also passes with review rows retained, other rows unpublished and unchanged evaluation replay. Normal apps restored after verification. | New business evaluations/closures still require decision thresholds and an agreed comment allowlist. Shared routes/permissions/retention, future audit replay and real ML artifacts remain open. | Complete remaining business configuration/contracts without enabling audit or notification. |
| 2026-11-08 | Implemented the requested simulator/control/React console. Three focused Python checks, two frontend session checks, Java/frontend/Docker builds, isolated gateway/control/review integration and live ADMIN/ANALYST browser checks pass. Local console is running on 5173 with bounded JVM settings; no normal business fixtures or thresholds were seeded. | Real ML data/model/known cases and comment/threshold policy remain pending. CUSTOMER APIs, cookie refresh, centralized audit, full health/Grafana and Kubernetes remain external or excluded. | Obtain the ML handoff and configure agreed business inputs; use `docs/SIMULATOR_CONSOLE.md` for the exact supported scope. |

## 14. Person B delivery checklist — external work tracked for completeness

Owner: **B**, except a shared module explicitly reassigned by agreement. A uses this section to track dependencies and integration readiness. The 74 source rules below retain their original IDs and French wording for traceability; each includes the source's expected test evidence.

Additional B handoff items not fully captured by the numbered rules:

- [ ] B01 — Deliver auth login/refresh/logout and ADMIN user create/list/status APIs; purge expired refresh records only after the documented extra day, retaining revoked but unexpired tokens for replay detection.
- [ ] B02 — Deliver customer create/update/detail/list/risk-profile APIs; prioritize indexed customer detail for A, provide demo seeds and filters, and document LOW/MEDIUM/HIGH thresholds.
- [ ] B03 — Deliver audit search/history APIs, all seven action mappers/allowlists, indexes and separate migration/application roles.
- [ ] B04 — Deliver notification list/unread-count/read APIs and Alertmanager webhook; provide optional email configuration and the required indexes.
- [ ] B05 — Deliver Flyway migrations and retention jobs for each owned service, including customer processed-event retention longer than possible replay.
- [ ] B06 — Deliver Gateway routing/security/configuration, common-core and the agreed shared-module contributions; keep `/internal/**`, ML and management routes private.
- [ ] B07 — Integrate A's relay into auth/customer, producing the four administrative events; verify no-op mutations publish nothing.
- [ ] B08 — Provide Dockerfiles, service READMEs, OpenAPI, probes, metrics and tests linked to every numbered rule below.

### Source rules and acceptance tests


#### Gateway — B

- [ ] **GW-R1** — Tout chemin non listé dans la configuration est refusé (`denyAll`). **Test attendu :** `GET /inconnu` avec un token valide : refusé.

- [ ] **GW-R2** — Seuls `/auth/login`, `/auth/refresh` et `/actuator/health/**` sont publics. **Test attendu :** Les autres chemins sans token : `401`.

- [ ] **GW-R3** — Seul RS256 est accepté. Le `kid` choisit la clé. Un `kid` inconnu ou absent donne `401`. **Test attendu :** Token `alg: none`, token signé par une autre clé, token sans `kid` : `401`.

- [ ] **GW-R4** — `/audit/**` exige le rôle `ADMIN` dès la Gateway. Les autres droits fins restent dans les services. **Test attendu :** `ANALYST` sur `/audit` : `403`.

- [ ] **GW-R5** — `Authorization` est transmis tel quel. Les en-têtes `X-User-*` envoyés par le client sont supprimés. **Test attendu :** Un `X-User-Role: ADMIN` envoyé n'atteint jamais le service.

- [ ] **GW-R6** — `X-Trace-Id` invalide est remplacé. Il est toujours renvoyé dans la réponse, y compris sur les erreurs. **Test attendu :** Valeur avec saut de ligne : remplacée, présente sur un `401`.

- [ ] **GW-R7** — Quota par utilisateur (clé = `sub`), avec un quota distinct et plus élevé pour `SYSTEM`, tous configurables. **Test attendu :** Dépassement : `429` avec `Retry-After`.

- [ ] **GW-R8** — Le quota de connexion s'applique par IP cliente réelle, jamais par IP de l'Ingress, et ne s'applique qu'à `/auth/login` et `/auth/refresh`. **Test attendu :** Deux clients différents ne partagent pas le même quota.

- [ ] **GW-R9** — Corps de requête limité en taille, en-têtes aussi. **Test attendu :** Corps trop gros : `413`.

- [ ] **GW-R10** — Aucun retry automatique sur `POST`. **Test attendu :** Service aval arrêté : une seule tentative.

- [ ] **GW-R11** — Délais de connexion et de réponse courts et configurables. **Test attendu :** Service lent : `504`. Service arrêté : `503`.

- [ ] **GW-R12** — Toute erreur suit `ErrorResponse`. Aucune trace de pile n'est renvoyée. **Test attendu :** Tous les cas d'erreur : même structure.

- [ ] **GW-R13** — Actuator sur le port 9090, limité à `health` et `prometheus`. **Test attendu :** `/actuator/env` sur 8080 et sur 9090 : `404`.

- [ ] **GW-R14** — `X-Served-By` (nom du pod) n'est ajouté que si l'option de démonstration est activée, parce qu'il révèle l'infrastructure. **Test attendu :** Option désactivée : en-tête absent.

- [ ] **GW-R15** — Origines CORS lues dans une variable d'environnement, jamais `*`. **Test attendu :** Origine non autorisée : requête bloquée.

- [ ] **GW-R16** — La readiness dépend seulement de l'état de l'application, jamais des services aval. **Test attendu :** `auth-service` arrêté : la Gateway reste prête.


#### Authentication — B

- [ ] **AUTH-R1** — Les mots de passe sont hashés avec BCrypt. Ils ne sont jamais renvoyés ni journalisés. **Test attendu :** Aucune réponse ni ligne de log ne contient le mot de passe ou son hash.

- [ ] **AUTH-R2** — L'email est mis en minuscules avant écriture. L'unicité est insensible à la casse. **Test attendu :** `Amina@x.ma` puis `amina@x.ma` : `409`.

- [ ] **AUTH-R3** — Email inconnu, mauvais mot de passe et compte désactivé donnent la même réponse `401`, avec une durée comparable. **Test attendu :** Trois requêtes, corps identiques.

- [ ] **AUTH-R4** — L'access token est signé en RS256, avec `kid`, et porte `iss`, `sub`, `email`, `role`, `iat`, `exp`. Sa durée est configurable et courte. **Test attendu :** Token décodé avec la clé publique : claims attendues.

- [ ] **AUTH-R5** — Le refresh token est une valeur aléatoire opaque de 256 bits, stockée uniquement sous forme de SHA-256. **Test attendu :** Aucune colonne ne contient le token en clair.

- [ ] **AUTH-R6** — Chaque rafraîchissement révoque l'ancien token et en émet un nouveau **dans la même transaction**. **Test attendu :** L'ancien token échoue après usage.

- [ ] **AUTH-R7** — Un token déjà révoqué qui est présenté révoque tous les refresh tokens de l'utilisateur et renvoie `401`. **Test attendu :** Rejeu : tous les tokens de l'utilisateur sont révoqués.

- [ ] **AUTH-R8** — Désactiver un compte révoque tous ses refresh tokens dans la même transaction. Ses access tokens restent valides jusqu'à leur expiration. **Test attendu :** Après désactivation, `refresh` échoue.

- [ ] **AUTH-R9** — Un `ADMIN` ne peut pas désactiver son propre compte ni le dernier `ADMIN` actif (`409`). **Test attendu :** Les deux cas renvoient `409`.

- [ ] **AUTH-R10** — Seul un `ADMIN` crée un compte et choisit son rôle. Le rôle ne vient jamais d'un autre acteur. **Test attendu :** `ANALYST` qui crée un compte : `403`.

- [ ] **AUTH-R11** — Le mot de passe respecte une longueur minimale configurable. **Test attendu :** Mot de passe trop court : `400` avec le champ en cause.

- [ ] **AUTH-R12** — `user.created` et `user.status_changed` s'écrivent dans l'outbox dans la même transaction que la donnée. Rien n'est publié si rien ne change. Le payload ne contient ni email ni nom. **Test attendu :** Créer un compte : une ligne d'outbox. Désactiver un compte déjà inactif : aucune.

- [ ] **AUTH-R13** — Les comptes initiaux sont créés au démarrage s'ils n'existent pas, avec des mots de passe lus dans l'environnement. Deux démarrages ne créent rien de plus. **Test attendu :** Démarrer deux fois : trois comptes.

- [ ] **AUTH-R14** — La clé privée n'existe que dans ce service. Elle se lit depuis un fichier monté, jamais depuis le dépôt ni l'image. **Test attendu :** `gitleaks` en CI. Aucune clé dans l'image.

- [ ] **AUTH-R15** — La déconnexion révoque le refresh token présenté. Une déconnexion répétée renvoie aussi `204`. **Test attendu :** Deux appels de suite : `204` les deux fois.


#### Customers — B

- [ ] **CUS-R1** — `customerId` suit `C-` suivi de chiffres, est unique et **ne change jamais** : un `PUT` ne le modifie pas. **Test attendu :** Doublon : `409`. `PUT` avec un autre identifiant dans le corps : ignoré ou `400`.

- [ ] **CUS-R2** — `country` est un code de deux lettres majuscules, `segment` une des trois valeurs. **Test attendu :** Pays de trois lettres : `400` avec le champ en cause.

- [ ] **CUS-R3** — `GET /customers/{id}` lit par l'index unique, sans charger le profil. Client inconnu : `404`. **Test attendu :** Test de charge S2 sans dégradation anormale.

- [ ] **CUS-R4** — Créer un client crée son profil (`LOW`, compteurs à zéro) dans la même transaction. **Test attendu :** Après création, le profil existe.

- [ ] **CUS-R5** — Un `PUT` qui ne change rien répond `200` et ne publie rien. **Test attendu :** Même corps deux fois : une seule entrée d'outbox.

- [ ] **CUS-R6** — `customer.created` et `customer.updated` s'écrivent dans l'outbox dans la même transaction. Le payload contient `customer_id`, l'auteur et les **noms** des champs modifiés, jamais leurs valeurs. **Test attendu :** Le nom du client est absent de l'événement.

- [ ] **CUS-R7** — L'auteur d'un changement vient de la claim `sub` du JWT, jamais du corps. **Test attendu :** Un `createdBy` envoyé dans le corps est ignoré.

- [x] **CUS-R8** — Traitement de `transaction.evaluated` en une seule transaction : insertion dans `processed_events` avec `ON CONFLICT DO NOTHING`, puis, si une ligne a été insérée, verrou d'écriture sur le profil, incrément, recalcul. L'acquittement vient après la validation. **Test attendu :** Même événement deux fois : un seul incrément.

- [x] **CUS-R9** — `transaction_count` augmente à chaque événement, `alert_count` aussi quand la décision est `BLOCK` ou `REVIEW`. **Test attendu :** Trois événements `APPROVE`, `REVIEW`, `BLOCK` : 3 et 2.

- [x] **CUS-R10** — Le niveau suit `RiskLevelPolicy`, avec des seuils lus dans l'environnement et documentés dans le rapport. **Test attendu :** Seuil atteint : niveau attendu.

- [x] **CUS-R11** — Un événement pour un client inconnu est une erreur de données : rejet sans remise en file, message dans la file d'échecs. **Test attendu :** Client inconnu : message dans `customer-profile.q.dlq`.

- [ ] **CUS-R12** — Une erreur d'infrastructure (base indisponible) fait réessayer le consommateur sans limite, avec un intervalle plafonné. Aucun message n'est perdu ni envoyé en file d'échecs. **Test attendu :** Base arrêtée une minute : tous les événements sont comptés après le retour.

- [ ] **CUS-R13** — Deux événements simultanés du même client sont tous deux comptés. **Test attendu :** Test avec deux threads.

- [ ] **CUS-R14** — Aucun nom de client dans les logs ni dans les événements. **Test attendu :** Revue des logs d'un scénario complet.

- [ ] **CUS-R15** — La readiness dépend de l'application et de la base, **pas de RabbitMQ** : une panne du broker ne doit pas retirer ce service du trafic de paiement. **Test attendu :** RabbitMQ arrêté : `GET /customers/{id}` répond toujours.


#### Audit — B

- [x] **AUD-R1** — `audit_log` est en ajout seul à trois niveaux : code (entité immuable, dépôt en lecture seule), déclencheur qui refuse `UPDATE`, `DELETE` et `TRUNCATE`, droits `SELECT` et `INSERT` seulement pour l'utilisateur applicatif. **Test attendu :** `UPDATE`, `DELETE`, `TRUNCATE` en SQL refusés, y compris par le propriétaire. `DELETE` avec `audit_app` refusé.

- [x] **AUD-R2** — L'application tourne avec `audit_app`. Les migrations tournent avec le propriétaire, dans un job séparé. **Test attendu :** Le pod applicatif ne détient pas le mot de passe du propriétaire.

- [x] **AUD-R3** — Chaque événement donne au plus une ligne : insertion avec `ON CONFLICT (event_id) DO NOTHING`, zéro ligne signifie doublon. **Test attendu :** Même `event_id` deux fois : une ligne.

- [x] **AUD-R4** — `details_json` est construit uniquement avec la liste blanche du type d'événement. Aucune feature de transaction, aucun email, aucun nom. **Test attendu :** Un événement contenant un champ `email` : le champ n'apparaît pas.

- [ ] **AUD-R5** — `actor` est un identifiant, jamais un nom ni un email. **Test attendu :** Revue des lignes produites par chacun des sept types.

- [ ] **AUD-R6** — `occurred_at` vient de l'enveloppe, `recorded_at` de l'horloge du service, les deux avec fuseau. **Test attendu :** Deux dates distinctes sur chaque ligne.

- [x] **AUD-R7** — Un message sans `event_id` ou `type`, ou de type inconnu, est une erreur de données : rejet sans remise en file, file d'échecs. **Test attendu :** Message invalide : pas de boucle, message dans `audit.q.dlq`.

- [ ] **AUD-R8** — Une erreur d'infrastructure fait réessayer le consommateur sans limite, avec un intervalle plafonné, sans file d'échecs. **Test attendu :** Base arrêtée : aucune perte, reprise au retour.

- [x] **AUD-R9** — Les événements peuvent arriver dans le désordre : l'historique d'une transaction est trié par `occurred_at`, puis par `id`. **Test attendu :** Deux événements inversés : ordre chronologique restitué.

- [ ] **AUD-R10** — Aucun endpoint d'écriture : ni `POST`, ni `PUT`, ni `PATCH`, ni `DELETE`. Lecture réservée à `ADMIN`. **Test attendu :** Ces verbes renvoient `405` ou `404`.

- [x] **AUD-R11** — `from` ne dépasse pas `to`, `size` est plafonné. **Test attendu :** `from` après `to` : `400`.

- [ ] **AUD-R12** — Ajouter une action exige une migration (contrainte `CHECK`), un mapper, une entrée dans la liste blanche et un test. **Test attendu :** Action inconnue de la base : insertion refusée.

- [ ] **AUD-R13** — `audit-service` n'appelle aucun autre service. **Test attendu :** Panne de tous les autres services : l'audit continue de consommer.


#### Notifications — B

- [x] **NOT-R1** — `transaction.blocked` crée une notification `BLOCK`, `transaction.review` une notification `REVIEW` avec `case_id`. **Test attendu :** Un événement de chaque type : un type et un `caseId` attendus.

- [x] **NOT-R2** — Anti-doublon : insertion avec `ON CONFLICT (event_id) DO NOTHING`, relecture par `event_id`. Un statut déjà `SENT` signifie doublon, acquittement sans rien faire. **Test attendu :** Même événement deux fois : une ligne.

- [x] **NOT-R3** — Un échec d'envoi met le statut à `FAILED` et déclenche un réessai. Les essais sont bornés et configurables. Une fois épuisés, le message va dans la file d'échecs. **Test attendu :** Échec puis réussite : `SENT`, une ligne. Échec permanent : message dans `notification.q.dlq`.

- [x] **NOT-R4** — Le canal du dashboard est toujours actif : la ligne en base **est** la notification. Une notification `FAILED` à cause d'un autre canal reste visible dans la liste. **Test attendu :** Email en panne : la notification apparaît quand même dans `GET /notifications`.

- [x] **NOT-R5** — L'état « lue » est partagé par toute l'équipe. Le marquer deux fois renvoie `200` sans erreur. **Test attendu :** Deux `PATCH` de suite : `200` les deux fois.

- [x] **NOT-R6** — La liste est triée par date décroissante, filtrable par `unread` et `type`, avec une taille plafonnée. Le compteur de non-lues passe par un index. **Test attendu :** `GET` avec `unread=true` : seulement les non-lues.

- [ ] **NOT-R7** — Le webhook `POST /internal/alerts` n'est jamais routé par la Gateway. Il exige un jeton secret comparé en temps constant et n'est joignable que depuis Alertmanager (NetworkPolicy). **Test attendu :** Appel sans jeton ou avec un mauvais jeton : `401`. Appel via la Gateway : `404`.

- [x] **NOT-R8** — Seules les alertes au statut `firing` créent une notification. Une alerte résolue est ignorée. **Test attendu :** Une alerte `resolved` : aucune ligne.

- [x] **NOT-R9** — L'`event_id` d'une alerte est dérivé de son empreinte et de sa date de début : la même alerte renvoyée n'est créée qu'une fois, une nouvelle occurrence est une nouvelle notification. **Test attendu :** Même alerte deux fois : une ligne. Même alerte avec une autre date de début : deux lignes.

- [ ] **NOT-R10** — Aucune donnée personnelle dans un message : identifiants de transaction et de dossier, motifs seulement. Le dashboard affiche le message comme **texte**, jamais comme HTML. **Test attendu :** Un message contenant `<script>` s'affiche tel quel.

- [ ] **NOT-R11** — Le texte d'une alerte est tronqué à 500 caractères et débarrassé des caractères de contrôle. **Test attendu :** Annotation de 2000 caractères : message de 500.

- [ ] **NOT-R12** — Erreur de données (message illisible, champ obligatoire absent) : rejet sans remise en file, file d'échecs. Erreur d'infrastructure (base indisponible) : réessai sans limite, intervalle plafonné. **Test attendu :** Base arrêtée : aucune perte.

- [ ] **NOT-R13** — Une tâche planifiée supprime les notifications lues de plus de `RETENTION_DAYS` jours, jamais les non-lues. **Test attendu :** Notification lue ancienne : supprimée. Non lue ancienne : conservée.

- [ ] **NOT-R14** — Aucun service n'appelle `notification-service` de façon synchrone dans une opération métier. **Test attendu :** Service arrêté : aucune transaction ne change de comportement.

- [ ] **NOT-R15** — La readiness dépend de l'application et de la base. **Test attendu :** Base arrêtée : le pod sort du trafic.

