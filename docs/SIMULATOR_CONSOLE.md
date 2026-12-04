# Simulator and operations console

For the current integrated audit, notification and synthetic simulator demo, see the [backend handoff](BACKEND_DELIVERY.md). The backend now consumes the console image from [fraud-frontend](https://github.com/ml-fintech-lamport/fraud-frontend). The November sections below record earlier milestones.


Implementation of `Conception – Simulateur de transactions et console frontend.md`, requested on 2026-11-08. The existing ownership boundaries and exclusion of audit/notification remain in force. This is local integration, not a claim that the full design's external dependencies are delivered.

## Start the local workspace

```bash
python3 scripts/init_local_env.py
bash scripts/prepare_local.sh --console
# Put the ML team's real data in simulator/data when available.
mkdir -p simulator/data

docker compose -f compose.yaml -f compose.console.yaml \
  --profile apps --profile console up --build -d
```

Open **http://localhost:5173**. Use the existing `admin@bank.internal` or `analyst1@bank.internal` account, with its generated password from ignored `.env`. The frontend contains no password and does not persist tokens. The optional `compose.console.yaml` bounds all five Java processes for small development VMs. It is not production or load-test sizing. Persistent application databases are preserved.

The normal stack has no real model adapter, agreed thresholds, approved review-comment policy or ML-team sample data until supplied. The console displays those missing states; it does not seed thresholds, fake predictions or claim model readiness. Existing transactions/reviews/customer records can still be inspected with the correct role. Set thresholds through the ADMIN rules screen only after choosing appropriate values. Set `REVIEW_ALLOWED_COMMENTS` server-side before closing new reviews.

Services added under the optional `console` profile:

- `frontend` serves the released React/TypeScript/Vite build with nginx-unprivileged. Localhost 5173 forwards to container 8088. The same-origin `/api` proxy connects to the gateway. The image includes the default runtime `config.json`. The team demo mounts its own configuration read-only.
- `simulator-control`: FastAPI on **internal port 8087 only**. JWT signature, issuer, audience, expiry, key ID, subject and ADMIN role are checked independently of the gateway. Gateway also restricts `/api/v1/simulator/**` to ADMIN. SYSTEM/ANALYST tokens are rejected. SYSTEM credentials come from environment; only the backend payment client receives its SYSTEM token.

Both new containers run non-root with read-only root filesystems, dropped capabilities, no-new-privileges, tmpfs and memory limits. Reports use a named writable volume owned by the application UID. No Docker socket or cluster credentials are mounted. Control metrics are not exposed through the gateway.

## What is implemented

- Dependency-free Python preparation, customer seeding, fixed-schedule simulation, manual sending and known-case CLI. See [simulator README](../simulator/README.md) for real-data requirements and exact formats.
- ADMIN control endpoints from the document: runs/list/detail/stop/report, manual transactions, known cases/list/run and paginated sample previews without features. Added `/capabilities` for truthful server limits and unavailable-data states. Contract snapshot: [control OpenAPI](../contracts/http/simulator-control.openapi.json).
- One active run; configured nominal original-request rate and duration ceilings; load disabled by default; bounded worker/manual capacity; duplicate comparisons; separate manual metrics; reports preserved on a volume. The server retains the most recent 50 reports in its API view; files remain on disk for operator retention. Initial/final run records include the initiating admin's subject. They are not centralized audit events.
- Memory-only access and refresh tokens, serialized rotation, one 401 retry, logout/revocation and 15-minute idle logout with warning. Reload deliberately signs out because the existing auth contract has no HttpOnly refresh cookie. No localStorage/sessionStorage or SYSTEM credentials in the frontend.
- ADMIN/ANALYST dashboard, server-paginated transaction ledger/detail, review claim/close for the assigned ANALYST, ADMIN read-only reviews, rules/history and ADMIN updates, ADMIN customer lookup/status changes, ADMIN simulation controls and configuration status. Sensitive changes require confirmation. Numeric custom features are never returned by the control API; transaction reads never expose them either.
- Simulator instance reporting through a server-generated `X-Served-By` response header on transaction-service.

The React console uses React Router, TanStack Query, React Hook Form and Zod. Service DTO types currently follow the implemented Java records; shared OpenAPI generation for existing Java APIs is still pending. The new control OpenAPI is generated from its FastAPI implementation. No new shared-module ownership is inferred.

## Deliberate contract differences and pending work

| Design item | Current implementation / remaining dependency |
| --- | --- |
| `idempotencyKey` JSON field | The live API uses the `Idempotency-Key` HTTP header. |
| CUSTOMER login and `/me` | Auth has only ADMIN, ANALYST, SYSTEM, SERVICE; no safe personal-history API. No CUSTOMER UI or unscoped fallback query was invented. |
| Suspended/closed customer decision recipes | Existing risk admission checks existence; status-based reasons such as CUSTOMER_UNVERIFIED are not implemented. Requires a backend/team contract change. |
| Audit page and simulator audit events | Excluded by the user's instruction. Local reports are not an audit-service substitute. |
| Notification page | Excluded by the user's instruction. |
| HttpOnly refresh cookie | Requires a coordinated auth/gateway change. Current documented memory-only fallback is used. |
| Real known cases/model-quality claims | Await held-out data, model/uncertainty artifacts, reference outputs and model/rule version pins from ML. |
| Review comments | Existing exact-value server allowlist remains authoritative; UI requires at least 10 characters as in the new design. No free-text policy is silently enabled. |
| Transaction decision/reason/date filters, oldest-first reviews | Current backend supports transaction status/customer filters and newest-first pages. UI exposes only supported filters/order. |
| Historical transaction trace ID | Read DTO does not persist/expose one. Submission results and API errors show available traces; no historical trace is invented. |
| System-wide health/Grafana dashboards | No gateway aggregation contract or Grafana deployment exists. System page shows only observed control configuration. |
| Kubernetes two replicas | P4's deployment work; simulator currently requires one replica/process to enforce one run. |
| Audit/retention and stopped-process recovery | Central audit and shared retention remain pending; interrupted runs are reported and never silently resumed/replayed. |

## Verification

Run focused checks (the control tests require its venv plus `httpx`):

```bash
PYTHONPATH=. services/simulator-control/.venv/bin/python -m unittest discover -s services/simulator-control/tests -v
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw -pl services/transaction-service,backend_FinTech/api-gateway -am -DskipTests package
python3 scripts/verify_http_integration.py --review-only --console
```

The HTTP scenario creates a separate project with random localhost ports, temporary synthetic fixtures and separate volumes; it deletes only that project. On this approximately 1.8 GiB Docker VM, stop normal application containers before running the isolated scenario and restore them afterward. The test-only ML adapter is never enabled in normal Compose. Browser checks of routing and unavailable-data screens use intercepted test fixtures, not model or live-backend acceptance evidence.

For frontend development, run `npm ci`, `npm test` and `npm run build` at the root of the frontend repository. Its development server accepts `GATEWAY_URL=http://127.0.0.1:18080 npm run dev` for the isolated demo. The default gateway port is 8080. [Frontend instructions](https://github.com/ml-fintech-lamport/fraud-frontend)

## Verified locally — 2026-11-08

- Three focused Python checks passed: ADMIN/ANALYST/SYSTEM boundaries, invalid/expired input handling, label and credential secrecy, amount-adjusted truth, one-run enforcement, stop/drain, reports, missing data and separate metrics.
- Two frontend session checks passed: concurrent 401s rotate once; a late refresh cannot resurrect a logged-out session.
- TypeScript/Vite production build and both new Docker images built successfully. Gateway/transaction changes compiled through the root Maven wrapper and their built JARs were packaged into the existing Java runtime images. Production npm audit reported zero known vulnerabilities at verification time; this is not a guarantee against future advisories.
- `verify_http_integration.py --review-only --console` passed on real isolated PostgreSQL/RabbitMQ and the gateway: existing JWT/review/finalization checks, direct and gateway ADMIN-only control access, server-side SYSTEM manual submission, nonempty served-by reporting, known-case replay and an automatic report with two identical replays. Test-only synthetic data and the deterministic ML fixture were removed with that project's volumes.
- Browser fixture checks passed ADMIN navigation, ANALYST route denial, unavailable-data controls, memory-only storage and mobile layout. Live browser checks then passed actual ADMIN and ANALYST login/navigation/logout through nginx on localhost:5173, strict CSP, dataset gating and mobile sign-out, without creating normal-stack transactions or changing business thresholds.
- The normal workspace is running with the optional small-VM JVM settings. Gateway/auth/customer and A's Java readiness checks return 200. ML liveness is up; real model readiness remains unavailable until artifacts are provided. The simulator health check is up and its capabilities report the missing dataset honestly.

The first console integration attempt exposed Docker Desktop's refusal to mount `/tmp` fixtures. The scenario now uses an ignored temporary directory under the shared project `.secrets` tree and cleans it afterward. No Docker Desktop sharing configuration or normal data volume was changed to work around it.

Local startup on 2026-11-09 uses `GATEWAY_PORT=8089` in `.env` because a separate Taskmanager application occupies 8080. The frontend remains on 5173 and its internal gateway proxy is unchanged. Direct CLI clients should use `--gateway http://localhost:8089`; the Vite development proxy would also need that port.
