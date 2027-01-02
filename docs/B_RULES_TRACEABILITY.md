# Person B: rule to test traceability

The 74 numbered rules of Person B (`PROJECT_CHECKLIST.md`, section 14) matched with the test that checks each one.
Checked on 2027-01-02 against `main` (commit `b4f54ac`). The match was made by reading the test names, and the bodies
when the name was not enough. The tests were **not run** for this table.

Legend: **Yes** the rule has a test that checks it. **Partly** a test covers one part, the missing part is written.
**No test** the code or configuration does it, nothing proves it.

## Summary

| Service | Rules | Yes | Partly | No test |
| --- | --- | --- | --- | --- |
| Gateway (GW) | 16 | 9 | 1 | 6 |
| Auth (AUTH) | 15 | 9 | 5 | 1 |
| Customer (CUS) | 15 | 10 | 3 | 2 |
| Audit (AUD) | 13 | 9 | 2 | 2 |
| Notification (NOT) | 15 | 7 | 6 | 2 |
| **Total** | **74** | **44** | **17** | **13** |

## Gateway (`GatewaySecurityTest`, `ClientIpResolverTest`, `RateLimiterTest`)

| Rule | Status | Test or gap |
| --- | --- | --- |
| GW-R1 | Yes | `unknown_paths_are_denied_even_with_a_valid_admin_token` |
| GW-R2 | Yes | `request_without_token_gets_401_in_the_common_format_with_a_trace_id` |
| GW-R3 | Yes | `forged_tokens_are_rejected_and_never_reach_the_service` (unknown `kid`, no `kid`, `alg: none`) |
| GW-R4 | No test | `/api/v1/audit/**` needs `ADMIN` in `SecurityConfig`, but no gateway test sends an `ANALYST` there (audit-service tests its own `403`) |
| GW-R5 | Yes | `identity_headers_sent_by_the_client_never_reach_the_service`, `valid_token_is_routed_and_forwarded_unchanged` |
| GW-R6 | Yes | `invalid_trace_id_is_replaced_and_a_valid_one_is_kept` |
| GW-R7 | Yes | `per_user_quota_returns_429_with_retry_after_without_affecting_other_users`, `system_role_has_a_higher_quota` |
| GW-R8 | Yes | `ClientIpResolverTest` (5 tests), `login_quota_per_ip_also_counts_an_encoded_variant_of_the_path` |
| GW-R9 | Partly | `oversized_body_is_refused_with_413`; the header size limit is configured but not tested |
| GW-R10 | No test | no retry filter is configured; nothing checks that a stopped service gets one attempt only |
| GW-R11 | Yes | `slow_service_gives_504`, `stopped_service_gives_503_in_the_common_format` |
| GW-R12 | Yes | `request_without_token...`, `stopped_service_gives_503_in_the_common_format` (common format) |
| GW-R13 | No test | port `9090` and `health,prometheus` are configured; the test turns the management port off (`-1`) |
| GW-R14 | No test | the gateway never adds `X-Served-By`; but see finding 1 below |
| GW-R15 | No test | `GATEWAY_ALLOWED_ORIGINS` is read and validated in `SecurityConfig`, no test |
| GW-R16 | No test | readiness group is `readinessState` only (`application.yml`), no test |

## Auth (`web/*ApiTest`, `account/*`, `security/JwtServiceTest`)

| Rule | Status | Test or gap |
| --- | --- | --- |
| AUTH-R1 | Partly | `passwordsAreStoredHashedNeverInClear`; "never logged" is not tested |
| AUTH-R2 | No test | `duplicateEmailGivesConflict` does not try another letter case |
| AUTH-R3 | Partly | `unknownEmailGivesTheSameMessageAsAWrongPassword`, `inactiveAccountIsRefusedEvenWithGoodPassword`; the code hashes a dummy password, the duration is not measured |
| AUTH-R4 | Yes | `tokenIsSignedWithRs256AndCarriesTheExpectedClaims` |
| AUTH-R5 | Yes | `onlyTheHashIsStoredNeverTheToken` |
| AUTH-R6 | Yes | `refreshRotatesTheTokenAndReplayKillsTheWholeFamily`, `sameTokenUsedTwiceAtTheSameTimeHasExactlyOneWinner` |
| AUTH-R7 | Yes | `refreshRotatesTheTokenAndReplayKillsTheWholeFamily` |
| AUTH-R8 | Yes | `disablingAUserBlocksLoginAndRefresh` |
| AUTH-R9 | Partly | `adminCannotDisableHisOwnAccount`; "last active ADMIN" has no test and no explicit check (it follows from the first rule, since only an admin can disable and not himself) |
| AUTH-R10 | Yes | `analystCannotCreateUsers` |
| AUTH-R11 | Yes | `weakPasswordsAreRefused` |
| AUTH-R12 | Yes | `creatingAUserWritesAUserCreatedEventInTheContractFormat`, `disablingAUserWritesOneStatusEventAndTheSecondCallWritesNothing`, `aRefusedCreationLeavesNoEventBehind` |
| AUTH-R13 | Yes | `startupCreatesFourAccountsOnlyOnce` (the rule says three accounts, there are now four with the service account) |
| AUTH-R14 | Partly | `gitleaks` runs in CI (`security.yml`); nothing checks that the image has no key |
| AUTH-R15 | Partly | `logoutRevokesTheRefreshToken`; a second logout answering `204` is not tested |

## Customer (`CustomerApiTest`, `OutboxTest`, `profile/*`, `AccessControlTest`, `TokenSecurityTest`)

| Rule | Status | Test or gap |
| --- | --- | --- |
| CUS-R1 | Partly | `creating_the_same_id_twice_returns_409_and_never_overwrites`; a `PUT` with another identifier in the body is not tested |
| CUS-R2 | Yes | `invalid_input_is_rejected_and_nothing_is_stored` (parameterised) |
| CUS-R3 | Yes | `unknown_customer_returns_404`; the load test (S2) is DevOps work and is not done yet |
| CUS-R4 | Yes | `admin_creates_a_customer_and_gets_a_default_risk_profile` |
| CUS-R5 | Yes | `identical_update_writes_nothing_but_a_real_change_does`, `an_update_that_changes_nothing_records_no_event` |
| CUS-R6 | Yes | `creating_a_customer_records_one_event_that_respects_the_contract`, `a_real_update_records_only_the_names_of_the_changed_fields`, `a_failed_operation_leaves_no_event_behind` |
| CUS-R7 | Partly | `OutboxTest` checks the `created_by` value of the event; no test sends a `createdBy` in the body |
| CUS-R8 | Yes | `aValidEventIsAppliedOnce`, `theSameEventDeliveredTwiceIsCountedOnce` |
| CUS-R9 | Yes | `anApprovedTransactionCountsButRaisesNoAlert`, `alertsRaiseTheRiskLevelAtTheConfiguredThresholds` |
| CUS-R10 | Yes | `alertsRaiseTheRiskLevelAtTheConfiguredThresholds`, `thresholdsMustBeCoherent`, `theRiskLevelNeverGoesDownEvenWithApprovedTransactions` |
| CUS-R11 | Yes | `anInvalidEventIsRejectedWithoutRetryAndNeverApplied`, `anUnknownCustomerIsRejectedAndTheEventIsNotMarkedAsProcessed` (routing to the dead letter queue belongs to the broker topology, not tested here) |
| CUS-R12 | Yes | `aTemporaryDatabaseProblemIsRetriedUntilItWorks` (unit level, no real database outage) |
| CUS-R13 | No test | no test with two threads on the same customer |
| CUS-R14 | No test | no test on logs and events (events are covered by `OutboxTest`) |
| CUS-R15 | Partly | RabbitMQ health is disabled in `application.yml` and readiness is `readinessState,db`; no test stops the broker |

## Audit (`AuditApiIntegrationTest`, `AuditDatabaseTest`, `AuditEventsTest`)

| Rule | Status | Test or gap |
| --- | --- | --- |
| AUD-R1 | Yes | `ownerCannotUpdateDeleteOrTruncate`, `applicationRoleCanInsertAndReadButNotModify` |
| AUD-R2 | Yes | the tests use `audit_app`; Flyway is disabled in the application (migrations job is DevOps, INF16) |
| AUD-R3 | Yes | `insertIsIdempotentOnEventId`, `sameEventDeliveredTwiceIsStoredOnceAndWithoutCardNumber` |
| AUD-R4 | Yes | `transactionEvaluatedIsStoredWithOnlyAllowedDetails`, `entriesHaveTheContractShapeAndNoSensitiveData` |
| AUD-R5 | Yes | `userCreatedIsRecordedAndActorSystemIsAService`, `userLockedIsAttributedToTheAuthService`, `reviewCompletedWithInvalidActorOrDecisionIsRefused` |
| AUD-R6 | Partly | `entriesHaveTheContractShapeAndNoSensitiveData` checks that both dates exist, not that they differ |
| AUD-R7 | Yes | `theListenerStoresValidEventsAndRejectsInvalidOnesWithoutRetry`, `unknownEventTypeIsRefused` |
| AUD-R8 | No test | no test stops the database |
| AUD-R9 | Yes | `historyOfATransactionIsChronological` |
| AUD-R10 | Partly | `auditIsForAdministratorsOnly`; no test sends `POST`, `PUT`, `PATCH`, `DELETE` (the controller only has two `GET`) |
| AUD-R11 | Yes | `invalidQueriesAreRefusedWith400` |
| AUD-R12 | Yes | `actionColumnRejectsUnknownValues` |
| AUD-R13 | No test | true by construction (the service has no HTTP client), not tested |

## Notification (`NotificationIntegrationTest`, `AlertWebhookTest`)

| Rule | Status | Test or gap |
| --- | --- | --- |
| NOT-R1 | Yes | `aBlockedTransactionEventCreatesABlockNotification`, `aReviewEventNeedsACaseId` |
| NOT-R2 | Yes | `sameEventDeliveredTwiceCreatesOneNotificationMarkedSent` |
| NOT-R3 | Partly | `aTemporaryDeliveryProblemAsksAlertmanagerToRetryLater` covers the webhook; the e-mail retry and dead letter path are not tested |
| NOT-R4 | No test | no test with the e-mail channel down |
| NOT-R5 | Partly | `unreadCountAndMarkAsRead`; marking twice is not tested |
| NOT-R6 | Yes | `unreadCountAndMarkAsRead`, `invalidPagingAndFiltersAreRefusedWith400` |
| NOT-R7 | Yes | `webhookRefusesRequestsWithoutTheSharedSecret`; the gateway test `internal_routes_are_never_reachable_through_the_gateway` covers the route |
| NOT-R8 | Yes | `resolvedAlertsAreIgnored` |
| NOT-R9 | Partly | `sameAlertAlwaysGetsTheSameEventIdSoDuplicatesAreIgnored`, `webhookStoresAFiringAlertOnlyOnce...`; a new start date giving a new notification is not tested |
| NOT-R10 | Partly | `emailsAreRedactedAndControlCharactersRemoved`; the `<script>` case is not tested (the display is the frontend's job) |
| NOT-R11 | Yes | `longMessagesAreCutAt500Characters`, `emailsAreRedactedAndControlCharactersRemoved` |
| NOT-R12 | Partly | `invalidOrUnknownEventsAreRejectedWithoutRetryAndStoreNothing`; no test stops the database |
| NOT-R13 | Yes | `purgeRemovesOnlyOldReadNotificationsAndAPurgedEventIsNeverRecreated` |
| NOT-R14 | No test | true by design (nobody calls the service), not tested |
| NOT-R15 | Partly | readiness is `readinessState,db` in `application.yml`; no test stops the database |

## Findings to handle

1. **`X-Served-By` is always sent by A's services.** `TraceIdFilter` in `transaction-service` and in
   `fraud-consumer-support` sets it on every response, with no option to turn it off. It reveals the pod name to the
   client (GW-R14 wants it only for the demo). Report to Acher; do not change his code without his agreement.
2. **No purge of expired refresh tokens** (auth-service) and **no purge of `processed_evaluations`** (customer-service).
   The rows only grow. The only scheduled job of B is the notification purge.
3. **The gateway tests turn the management port off**, so the port `9090`, the readiness group and CORS are never
   exercised. A small test would close GW-R13, GW-R15 and GW-R16.
4. **NOT-R7 expects `404` for a call through the gateway; the gateway answers `403`** (`denyAll`, checked by
   `internal_routes_are_never_reachable_through_the_gateway`). Change the rule text or the behaviour.
5. **AUTH-R13 says three initial accounts**; the service now creates four (the service account of
   transaction-service). Update the rule text or the test name.

The tests that need a database use Testcontainers, so running them needs Docker.
