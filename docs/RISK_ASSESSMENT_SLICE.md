# Risk assessment application layer — 2026-11-06

The later [FinTech integration](FINTECH_INTEGRATION.md) exposes authenticated assessment/review/rules APIs using the delivered auth contract. This document retains the original risk/circuit choices; earlier HTTP/auth pending notes are superseded by that integration.

This slice implements Person A's risk-service internals. It is not a completed payment flow or an agreed shared contract. No HTTP business endpoint is exposed. Update 2026-11-07: the reusable relay now publishes to RabbitMQ when explicitly enabled; normal local startup keeps it disabled pending shared contracts/topology.

## Implemented boundary

`RiskAssessmentService.assess(AssessmentRequest, traceId)` accepts transaction/customer identifiers and a nonempty map of finite numeric features. It returns the stored decision, reason, nullable scores/model/timing, rules version, threshold snapshots, optional case ID and decision timestamp. The service reads only `risk_db`.

The ML client uses the existing FastAPI shell's snake_case request/response. The model's binary `prediction` is validated but does not decide the payment; the risk engine applies uncertainty first. The HTTP call has separate connect and whole-response budgets, does not follow redirects and adds no application retry. An interrupted caller aborts instead of persisting fallback. Update 2026-11-07: a Resilience4j circuit now wraps the HTTP client. Open/rejected calls return missing prediction without HTTP; bounded half-open probes restore normal calls after recovery. Invalid contracts propagate without affecting availability statistics.

Database writes use a short transaction after inference. `INSERT ... ON CONFLICT (transaction_id) DO NOTHING` elects the decision writer. At READ COMMITTED isolation, a losing caller reads the winner's committed result. A unique review-case transaction ID and the single winning write path prevent duplicate cases/events. A rolled-back winner allows another caller to insert. Simultaneous requests may infer twice, but persist one decision.

Threshold snapshots preserve the values actually applied, independently of later rule changes. Initial rules must be supplied explicitly; no demo thresholds are installed by migrations. Test-only values are not calibrated production policy.

## Provisional choices awaiting agreement

| Checklist decision | Implemented proposal / remaining dependency |
| --- | --- |
| C04 / C13 | Application method only. HTTP DTOs, error mapping, JWT and internal authentication remain pending with B. |
| C05 | Outbox envelope has UUID `event_id`, `type` equal to the routing key, integer `schema_version: 1`, UTC `occurred_at`, validated `trace_id`, and `payload`. Consumers must agree before publication. |
| C06 | Matches the current FastAPI shell; actual feature names/order, artifact adapter, probability calibration and uncertainty semantics still require the ML team's handoff. |
| C09 / C10 | Existing transaction ID returns its original committed assessment without re-inference. Transaction-service must enforce content identity and reconcile its state after a lost response. Changed-payload behavior and early review-completion handling remain open. |
| C11 | Transport failure, timeout and HTTP 5xx produce missing prediction/fallback. Other non-200 responses and malformed/invalid predictions stop with no persisted decision. Final policy and HTTP mapping remain unagreed. |
| C14 | Development defaults: 500 ms connect, 1500 ms whole-response budget, 5 s database write transaction. Circuit: last 10 calls, minimum 5, 50% unavailable threshold, 30 s cooldown, 2 half-open probes. Slow-call threshold is the response deadline at 100% slow-call rate. No application retry; production tuning still requires measurements/agreement. |

The `transaction.evaluated` payload currently includes `transaction_id`, `customer_id`, `decision`, `reason`, `probability`, `uncertainty`, `model_version` and `rules_version`. For FALLBACK the scores and model version are explicit JSON nulls. `transaction.blocked` includes transaction ID and reason; `transaction.review` also includes `case_id`. None contains features or customer names. All events for one decision use its stored timestamp and one trace ID, with distinct event IDs.

## Next implementation work

1. Agree JWT/shared contracts with B, then expose the authenticated assessment endpoint.
2. Wire the implemented [transaction persistence/idempotency layer](TRANSACTION_EVALUATION_SLICE.md) to real customer/risk HTTP clients after agreeing the provisional customer-outage and duplicate-request policies.
3. Agree event samples/topology with B and integrate the verified reusable writer/relay into B's producers before enabling shared publication. See [outbox integration](../libraries/fraud-outbox/README.md).
4. Implement review/rules APIs and recovery consumers; measure/tune the implemented circuit's provisional defaults.
5. Integrate the ML team's supplied artifact adapter; training and statistical validation remain theirs.

Implementation references: [Spring JDBC transaction participation](https://docs.spring.io/spring-framework/reference/6.2/data-access/jdbc/connections.html), [JDK 21 asynchronous HTTP and cancellation](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/HttpClient.html), [Resilience4j circuit states and configuration](https://resilience4j.readme.io/docs/circuitbreaker). Verification results are maintained in [FOUNDATION_STATUS.md](FOUNDATION_STATUS.md).
