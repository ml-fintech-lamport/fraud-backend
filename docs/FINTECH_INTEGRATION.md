# Integration of the delivered backend_FinTech services

**Current scope.** The [December handoff](BACKEND_DELIVERY.md) adds audit and notification routes, all event bindings, profile updates and versioned OpenAPI. Use that guide for current startup, ports and verification. The following sections describe the original November integration of gateway, auth and customer.

The user authorized this integration on 2026-11-07. Gateway, auth and customer remain in `backend_FinTech/` and are now modules of the root Maven reactor and services in the root Compose setup. They retain B's ownership and independent Spring Boot parent. Gateway remains reactive and has no dependency on A's servlet services. Audit and notification are excluded: no modules, containers or gateway routes were added for them, and their imported gateway routes were removed.

## Findings from the supplied code

| Delivered component | Existing implementation | Integration work |
| --- | --- | --- |
| api-gateway | Reactive routing, offline RS256 verification with `kid`, rate limits, errors, trace and identity-header filtering | Routes point to the combined stack; audit/notification routes removed; unused risk-decisions route omitted; trace syntax aligned |
| auth-service | Login/refresh/logout, user administration, bootstrap accounts, RS256 signing, internal SERVICE-token endpoint and its own outbox | Separate `auth_db`/account, generated local signing identity, mounted keys, bootstrap credentials and configurable broker/disabled relay |
| customer-service | Customer CRUD, risk-profile reads, authorization, PostgreSQL migrations and its own outbox | Separate `customer_db`/account, public-key mount, configurable broker/disabled relay; real transaction existence lookup |
| A's services | Transaction persistence/idempotency, risk assessment, ML HTTP/circuit handling, review/rule application services, reusable outbox | Authenticated HTTP adapters/controllers, local JWT/error/trace integration and transaction read APIs |

The imported outbox schemas are different: auth uses its own entity/body schema; customer uses UUID IDs, `event_type` and a text payload; A's reusable relay expects its documented numeric-ID/JSONB schema. They have not been silently interchanged. B’s publishers default to disabled. Root Compose enables A’s relay only for `review.completed`; other pending rows remain durable. B's relays also lack the reusable relay's mandatory-return safeguards. Shared topology, migration/relay handoff and consumer integration are still pending; no audit, notification or customer-counter delivery is claimed.

The supplied private key is not used by the integrated stack. `init_local_env.py` creates a separate ignored RSA key pair under `.secrets/jwt`. It preserves existing credentials and keys and appends only missing local settings. Auth runs as the configured local UID/GID so the private key can remain mode 0600. Other services mount only public keys. Key rotation is explicit; restarting services reloads their keys. The delivered auth/customer decoders still use a configured single public key, whereas gateway/transaction/risk select from public-key files by `kid`.

## Implemented HTTP contract

Tokens use issuer `fraud-auth`, audience `fraud-platform`, RS256, `kid=k1` for local development, a scalar `role` claim and a subject used as the actor ID. A's services verify signature, issuer, audience, expiry, subject and role offline and reject missing/unknown key IDs. Empty A-side key configuration rejects all business tokens; an explicitly configured invalid key directory fails startup. Existing JWTs remain usable during an auth outage. SERVICE tokens are cached until shortly before expiration; cache loss/expiry still requires auth to be available.

| Request | Allowed identity | Behavior |
| --- | --- | --- |
| `POST /api/v1/transactions/evaluate` | SYSTEM | Requires `Idempotency-Key`; stores/replays the decision |
| `GET /api/v1/transactions` and `/{transactionId}` | ANALYST, ADMIN | Bounded pagination, optional `status`/`customerId`; no raw feature vectors in read responses |
| `POST /internal/risk/assess` | SERVICE | Accepts `transactionId`, `customerId`, numeric `features`; not routed by gateway |
| `GET /api/v1/review-cases` and `/{id}` | ANALYST, ADMIN | Status-filtered reads |
| `POST /api/v1/review-cases/{id}/claim` | ANALYST | Atomic owner claim |
| `PUT /api/v1/review-cases/{id}` | Assigned ANALYST | `finalDecision` and permitted `comment`; atomic closure/outbox |
| `GET /api/v1/decision-rules` | ANALYST, ADMIN | Active rule plus history |
| `PUT /api/v1/decision-rules` | ADMIN | Required finite [0,1] `probabilityThreshold` and `uncertaintyThreshold` |

Transaction evaluation accepts `transactionId`, customer ID matching `C-[0-9]{1,10}`, positive decimal `amount` (15 integer/4 fractional digits), uppercase three-letter `currency`, ISO `timestamp` and a nonempty numeric `features` object (up to 512 entries). The response has `transactionId`, `decision`, `fraudProbability`, `uncertainty`, `modelVersion`, and `reason`. Fallback preserves null scores/model.

Transaction-service obtains a SERVICE token using its own `transaction-service@service.internal` credentials at `/internal/auth/service-token`. It uses this token for customer lookup and internal risk assessment. A caller's SYSTEM token is not forwarded to customer. This adapts the earlier SYSTEM-only internal-assessment proposal to the actual delivered SERVICE contract. Auth's internal endpoint and risk's internal endpoint remain blocked at the gateway; production network policies are still needed.

The customer risk profile is optional and is not fetched: the supplied service does not allow SERVICE access to that endpoint. ML features remain mandatory and independent of it. The ML shell has no JWT adapter; it is called on the internal Compose network, with localhost-only development publishing. Production risk-to-ML access control remains an infrastructure handoff.

Trace IDs use `[A-Za-z0-9_-]{1,64}` throughout the combined HTTP path. Missing/invalid values are replaced, returned in `X-Trace-Id` and propagated to downstream calls and outbox events. Errors use the delivered envelope fields: `timestamp`, `status`, `error`, `message`, `path`, `traceId`, `details`. This is implemented locally in A's services, not a transfer or replacement of the pending shared modules.

## Failure and recovery behavior

- Invalid input: 400, including field details for bean validation; absent/invalid token: 401; wrong role: 403.
- Same key/content: 200 with the original stored decision, without a customer/risk call. Different content or a different key for the same transaction: 409. A live claim returns 409 with `Retry-After: 1`.
- Confirmed customer 404: 422 without transaction writes. Unavailable, unauthorized or malformed customer lookup: 503 without transaction writes.
- Risk transport/auth/5xx failure: 503; the committed receipt stays RECEIVED and the claim is released for same-key retry. Unexpected successful response content: 502. Risk persists one decision per transaction ID if a response is lost.
- Missing rules: risk 503, propagated as recoverable transaction 503. No thresholds are seeded into the development stack.
- ML transport/5xx/open circuit: persisted REVIEW/FALLBACK. Invalid ML responses still fail assessment without storing a decision.
- Closing a review writes one `review.completed` event. The optional transaction consumer now records the outcome and moves PENDING_REVIEW to FINALIZED, including durable recovery when the event arrives before evaluation completion. Root Compose now provisions its topology and enables filtered review delivery; see [review completion](REVIEW_COMPLETION_SLICE.md).

HTTP calls have bounded whole-response timeouts and no automatic retries. Defaults are 1 second for customer, 3 seconds for auth and 3 seconds for risk and a 30-second evaluation lease. The lease must exceed internal authentication/wait plus risk budgets. These are development defaults, not measured production guarantees.

## Local operation

```bash
python3 scripts/init_local_env.py
bash scripts/prepare_local.sh
docker compose --profile apps up --build -d
```

`prepare_local.sh` adds only missing auth/customer roles and databases to an existing PostgreSQL volume. It does not reset A's databases or rotate existing role passwords. First initialization creates all four databases. Local initialization also generates ignored RabbitMQ definitions containing the review topology and the local account's salted password hash. Keep the broker hostname stable; see [review activation](REVIEW_COMPLETION_SLICE.md) when upgrading an existing volume. Do not run the imported per-service Compose files alongside the root stack; those remain supplied standalone examples.

Gateway: `http://localhost:8080`; management: `http://localhost:9090`. Direct service ports 8081–8084 and ML 8000 remain localhost-only for development. Bootstrap logins are `system@bank.internal`, `admin@bank.internal`, `analyst1@bank.internal`, and `analyst2@bank.internal`; their generated passwords are in the ignored `.env`. Credentials and tokens must not be committed. Changed bootstrap passwords do not update existing accounts automatically.

New review closures require `REVIEW_ALLOWED_COMMENTS` to contain the approved exact comment values. The default remains empty pending the no-personal-data agreement. The tests configure fixture comments only. A real model adapter and calibrated thresholds still come from the ML-team handoff; no training implementation was added.

## Focused verification

Build all Java modules with the root wrapper: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw -DskipTests package` (adjust JDK path if needed).

After building images, run `python3 scripts/verify_http_integration.py`. This creates a uniquely named Compose project with separate database/broker volumes and random localhost ports. Its explicit test-only FastAPI adapter supplies deterministic scores to verify transport and decisions; it is never enabled in normal Compose. Test thresholds, review comments and bounded JVM memory settings live only in that isolated stack. Cleanup removes only that project's containers/volumes, including after a failure. Failure logs are retained under ignored `.secrets/`.

On a small Docker VM (this workspace has about 1.8 GiB), running the normal Java applications and the isolated six-application scenario together can exhaust memory. Temporarily stop the normal application containers for the scenario and restore them afterward; retain all normal volumes. `--review-only` skips the already verified outage scenarios.

The scenario covers actual auth login and service-token acquisition, gateway routing, direct service JWT rejection, role errors, customer lookup, APPROVE/BLOCK/REVIEW, replay/conflict, review closure, outbox trace, ML fallback, customer failure, risk recovery, and auth downtime with cached tokens. It does not validate trained-model quality, broker delivery to B's consumers, customer risk-profile counters, a production deployment or full process-kill recovery. The updated scenario uses the same boot-loaded review topology and routing-key filter as normal Compose and verifies broker-driven FINALIZED, final review metadata and unchanged evaluation replay; other risk events remain unpublished in the outbox. Use `python3 scripts/verify_http_integration.py --review-only` to run through review completion and skip the outage scenarios.

**Verified 2026-11-07:** The updated isolated Docker scenario passed on PostgreSQL 17/RabbitMQ 4 after rebuilding transaction-service. Actual analyst closure → risk outbox relay → RabbitMQ → transaction FINALIZED, final review metadata and original evaluation replay passed alongside JWT/role checks, all three risk outcomes, ML fallback, customer/risk outage recovery and auth downtime with cached tokens. Its containers/volumes were removed; the existing root stack was preserved. This uses deterministic test-only ML artifacts and test-only holding topology for non-review risk events, not shared-consumer delivery.

**Verified 2026-11-08:** Root Compose review delivery is enabled. Three relay persistence checks and the fresh isolated `--review-only` scenario pass using the filtered relay and generated broker definitions, with non-review events still pending. A normal-stack synthetic review also reached FINALIZED. The normal applications were restored and test data/volumes cleaned. See [activation evidence and remaining configuration](REVIEW_COMPLETION_SLICE.md).
