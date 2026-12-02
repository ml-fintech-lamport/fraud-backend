# Transaction evaluation internals — 2026-11-07

The later [FinTech integration](FINTECH_INTEGRATION.md) wires authenticated evaluation/read APIs and real customer/risk clients. The [review-completion slice](REVIEW_COMPLETION_SLICE.md) adds durable early-event recovery and finalization. This document retains the original persistence decisions; references below to pending HTTP adapters describe the earlier slice.

This slice implements Person A's transaction persistence and evaluation orchestration. It is an application-layer implementation, not a completed payment HTTP flow. Business routes remain denied. Customer/risk HTTP clients, JWT integration, endpoint DTO/error contracts and review-event handling remain pending.

## Implemented behavior

`TransactionEvaluationService.evaluate(idempotencyKey, request, traceId)` accepts validated identifiers, a positive `NUMERIC(19,4)`-compatible amount, uppercase three-letter currency, timestamp and finite numeric features. It accepts explicit `CustomerLookup` and `RiskAssessor` adapters and a positive claim duration. There are no fake/default production adapters, and the orchestrator is not registered as a Spring bean until real adapters are wired. `TransactionStore` is the Spring-managed database component.

The content hash is SHA-256 over a canonical representation of transaction/customer IDs, amount, currency, timestamp and sorted feature names/values. Amount scale and feature-map order do not change identity. Trace IDs and the idempotency key are excluded. The original timestamp's precision remains part of identity. The hash representation must remain compatible for previously stored keys; changing it requires a migration/versioning plan.

Completed matching requests replay the stored decision without customer or risk calls. A changed request under the same key, or the same transaction ID under a different key, raises `CONFLICT`. New requests require confirmed customer existence. Confirmed absence and an unavailable lookup are distinct failures, and neither creates a transaction.

Receipt, idempotency key and an expiring UUID evaluation claim commit atomically before calling risk. The network call runs outside any database transaction. A concurrent matching request receives `IN_PROGRESS` while the claim is live, or the saved response if completion already committed. Unique constraints and rollback prevent duplicate transaction rows and orphan receipts.

On a valid risk response, status becomes `EVALUATED` for APPROVE/BLOCK or `PENDING_REVIEW` for REVIEW. The response and status commit together, and the claim is cleared. Invalid/mismatched responses do not advance status. Risk remains the only decision-maker; transaction-service validates the boundary value without reimplementing risk thresholds. FALLBACK preserves absent scores/model as JSON nulls.

An unavailable risk call or failed completion leaves `RECEIVED` and releases the claim so the same key can retry. Admission is not repeated for a receipt already committed after a successful customer check. A retry asks risk for the same transaction ID, relying on risk's existing persisted-decision replay. If claim release also fails, its error is suppressed onto the original failure and lease expiry still permits recovery.

V2 adds a token and expiry to `idempotency_keys`; V1 remains unchanged. Database time controls expiry. An abandoned claim can be replaced after expiry, and an old token cannot complete or release the replacement. A late worker receives the stored result if another worker already completed. Expiry can permit overlapping risk calls if an old worker is still running; risk's transaction-ID uniqueness guarantees one persisted decision, not exactly one network/inference attempt. Choose the lease longer than the eventual bounded risk-call budget; no production duration is chosen here (tests use 30 seconds).

Replay preserves the original evaluation response even if the transaction later becomes `FINALIZED`. The test changes that status directly only to verify replay stability; there is no review-completion consumer yet.

## Provisional integration choices

| Decision | Implemented proposal / remaining agreement |
| --- | --- |
| C04 / C13 | Application ports only; no public/internal HTTP contract, JWT implementation, token propagation or automatic error-to-status mapping is claimed. |
| C07 | New admission fails closed on unknown/unavailable customer. No profile lookup is needed for ML features. Distinguish confirmed absence (proposed HTTP 422) from outage (proposed 503). This resolves neither document conflict nor team agreement. |
| C08 | Completed replay and resumption of an admitted receipt occur before any customer call, so later customer outages cannot prevent recovery. Agreement remains open. |
| C09 | Same key/content under a live claim: `IN_PROGRESS` (proposed HTTP 409). Changed content or a new key for an existing transaction: `CONFLICT` (proposed HTTP 409). No duplicate decision identity is created. |
| C10 | Lost risk response recovers through the same transaction ID; local failed response persistence rolls back the status change. Early `ReviewCompleted` arrival, consumer deduplication and actual process-kill recovery remain pending. |
| C14 | Database write transactions use a 5-second timeout; claim duration is supplied by the adapter wiring. Measured HTTP budgets, retries and public retry hints remain pending. |

## Verification

Three focused `TransactionPersistenceTest` methods boot the real Spring application and apply V1/V2 on isolated PostgreSQL 17 schemas. They verify canonical replay, key/content conflicts, concurrent submissions, receipt/status rollback, timeout resumption, claim expiry and stale-worker fencing. Customer/risk boundaries are test fixtures; this is not a live cross-service payment check. Each schema is removed afterward.

Run from the repository root:

```bash
# Set JAVA_HOME to your installed JDK 21 if needed.
bash scripts/verify_local.sh
```

The script supplies `TEST_TRANSACTION_DB_URL`, `TEST_TRANSACTION_DB_USER` and `TEST_TRANSACTION_DB_PASSWORD` from local Compose credentials, alongside the existing risk/RabbitMQ settings. Without the transaction variables these three checks skip. Root Maven verification passed all 13 Java checks with zero skips on 2026-11-07.

The updated transaction Docker image also built and restarted successfully. Its readiness returned HTTP 200 / UP, and its own PostgreSQL database recorded V1/V2 as successful. No payment rows or temporary transaction-test schemas were left behind.
