# Review and decision-rule application layer

The later [FinTech integration](FINTECH_INTEGRATION.md) adds JWT verification and controllers for these services. The [review-completion slice](REVIEW_COMPLETION_SLICE.md) now implements transaction finalization. Shared publication activation and the comment agreement remain pending. HTTP-pending notes below describe the original application-layer slice.

Status: implemented inside A's risk-management-service. Business HTTP endpoints, verified JWT identities, shared DTO/error contracts and consumer integration remain pending. Existing business routes remain denied. These application services must be called through their Spring proxies for method authorization and database transactions to apply.

## Human review

`ReviewCaseService` provides detail, status-filtered pagination, claim and closure. ANALYST and ADMIN can read. Only ANALYST without ADMIN can claim/close; even a dual-role administrator cannot perform review actions. The identity comes from `Authentication.name`, which the future JWT adapter must populate from verified `sub`.

Claiming locks the case row. The same analyst can repeat a claim while it is open; another analyst receives `ALREADY_CLAIMED`. Closed cases cannot be claimed. Only the assigned analyst can close, with `APPROVED` or `REJECTED` and a valid comment. Closure and one `review.completed` outbox entry commit together. A repeated closure by the owner with the same decision and normalized comment returns the stored result; changed content conflicts. The original automated risk decision remains unchanged.

C17's comment contract is still unresolved. The current provisional policy permits only exact configured comment values after trimming, with a 500-character limit and no control characters. `REVIEW_ALLOWED_COMMENTS` is a comma-separated allowlist; its empty default prevents new closures with `COMMENT_POLICY_UNAVAILABLE`. This is not automatic personal-data detection: configured values must be reviewed before use. Existing identical closure replays remain available after a policy change. Test-only values are `CUSTOMER_CONFIRMED` and `FRAUD_CONFIRMED`; they are not a team-approved vocabulary.

The provisional event payload contains `transaction_id`, `case_id`, `analyst_id`, `final_decision` and `comment`. C05 must resolve `analyst_id` versus B's documented audit actor mapping before shared publication. Transaction finalization and early/out-of-order event handling remain TX14/TX15 work.

## Decision rules

`DecisionRulesService.list` returns the active version and paginated history from one repeatable-read snapshot. ANALYST/ADMIN can read; only ADMIN can update. Both thresholds are required, finite and within [0,1]. No production or demo thresholds are seeded.

Updates serialize with a short database table write lock, including initialization when there is no existing row to lock. Ordinary assessment reads remain possible. Each changed pair of thresholds creates the next version, preserves the previous thresholds/authorship/time, switches the active marker, and writes `rules.changed` in one transaction. Identical current thresholds return the existing version without a new event. This is current-state no-op behavior, not durable request-key idempotency: retrying an older change after another administrator's update can create a new version.

The event payload contains `version`, `author`, `old_thresholds` (null on initialization) and `new_thresholds`. Each threshold object has `probability_threshold` and `uncertainty_threshold`. The author comes from `Authentication.name`; real JWT verification is still pending. C05 must agree the shared payload. Existing assessments retain their threshold snapshots and replay unchanged; newly assessed transactions use the active version they read before inference. An assessment already in flight may finish with its earlier version.

## Configuration and checks

`REVIEW_MAX_PAGE_SIZE` and `RULES_MAX_PAGE_SIZE` default to 100 and are passed through Compose. Both services use zero-based pages and reject invalid sizes. Shared HTTP pagination/error mapping remains pending. Outbox publication still defaults to disabled.

The two `ReviewPersistenceTest` and two `DecisionRulesPersistenceTest` checks use actual Spring method-security/transaction proxies and isolated PostgreSQL schemas. They exercise roles, ownership, concurrent claims/closures/rule updates, unchanged-update replay, validation, outbox rollback, event payloads and preservation of historical assessments. Test authentications are fixtures, not signed JWTs.

Run these four checks against a development database with `TEST_RISK_DB_URL`, `TEST_RISK_DB_USER` and `TEST_RISK_DB_PASSWORD` configured:

```bash
./mvnw -pl services/risk-management-service -am \
  -Dtest=ReviewPersistenceTest,DecisionRulesPersistenceTest \
  -Dsurefire.failIfNoSpecifiedTests=false verify
```

They skip without the database variables. The local Docker alternative is the same Maven arguments passed to `bash scripts/verify_local.sh`.

## Next integration handoff

Before opening the APIs, agree B's JWT key/issuer/audience/role mapping, shared DTOs/errors, and internal authentication. Map the verified subject to the service identity, then implement review/rules controllers with bounded validation and trace propagation. Agree HTTP mappings for review conflicts and unavailable comment policy. Agree event payloads and broker routing before enabling publication. ML supplies calibrated initial thresholds; A implements their serving and administration.
