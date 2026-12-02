# Project collaboration context

- The user is Person A. A owns transaction-service, risk-management-service, the ML inference service and the reusable outbox relay.
- Model training, benchmarking, statistical validation and uncertainty-method research belong to the separate ML team. A serves their artifacts; do not transfer training to A or ML-service implementation away from A.
- Person B owns gateway, auth, customer, audit and notification services. Shared-module transfers remain subject to the decisions in PROJECT_CHECKLIST.md.
- Use PROJECT_CHECKLIST.md and docs/FOUNDATION_STATUS.md for current scope and evidence. User corrections override the original design documents.
- The user prefers few tests. Use compilation and small, meaningful checks for the behavior changed; avoid broad or repetitive test suites unless necessary for a concrete risk.
- Do not mark skeleton/configuration work as a completed business flow. Keep incomplete work and dependencies explicit in the checklist.
- The unused demo/ starter was removed at the user’s request. Active Java modules are defined by the root pom.xml; use the root Maven wrapper.
- On 2026-12-01 the user explicitly expanded the November integration to include B's missing audit and notification services. Both are now part of the root stack and remain B-owned. Use docs/BACKEND_DELIVERY.md for the current handoff, contracts and verification.
