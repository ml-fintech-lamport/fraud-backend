# Team launch guide and missing transaction-flow work

Updated 1 December 2026. For the standalone synthetic demo, run `python3 scripts/team_demo.py` and open http://localhost:15173. All five B services are included. The current accounts, roles, ports, broker topology, verified flows and fixture limitations are in the [backend handoff](BACKEND_DELIVERY.md).

## 1. Standard stack

The standard stack uses externally supplied thresholds, comments, data and model settings. The isolated demo supplies its own development fixtures. The instructions below cover the standard stack and the handoff to the ML team.

The console comes from a versioned container image. To edit it, use the separate [frontend repository](https://github.com/ml-fintech-lamport/fraud-frontend).

## 2. Missing pieces and owners

| Missing piece | Effect on the flow | Who supplies or implements it | Completion check |
| --- | --- | --- | --- |
| Real held-out samples and feature schema | Console manual submission and automatic runs are disabled | ML team supplies data/schema; A connects the simulator | Simulator reports dataset ready and shows samples |
| Customers used by the simulator | Unknown customer returns 422 | Local operator seeds through B's implemented customer API | Selected customer exists; automatic pool IDs exist |
| Initial probability and uncertainty thresholds | Risk assessment returns 503 without active rules | ML/business owners agree values; ADMIN saves them | Rules screen shows an active version |
| Model, preprocessing, uncertainty artifacts and reference outputs | Real scoring is unavailable; with rules present, ML unavailability produces REVIEW/FALLBACK | ML team supplies validated artifacts; A implements the inference adapter and dependencies | ML `/ready` is 200 and reference predictions match |
| Approved exact review comments | New review closure is unavailable | Team agrees the vocabulary; operator configures A's risk service | Assigned ANALYST can close using an allowed comment |
| Version-pinned known cases | Model-dependent acceptance cannot be claimed | ML team supplies expectations; A connects the cases | Cases pass against the intended model/rules versions |
| Production deployment, network policy, observability and load validation | Local startup is not production acceptance | P4/infrastructure, coordinated with service owners | Deployment-specific acceptance evidence |


## 3. Launch on another developer's machine

Run everything from the repository root. Prerequisites: Docker with Compose and a running daemon, Bash, Python 3 and OpenSSL. Local Java builds require JDK 21 and the root Maven wrapper; Docker builds supply their build environments. Host Node is only needed for frontend development outside Docker.

```bash
python3 scripts/init_local_env.py
bash scripts/prepare_local.sh --console
mkdir -p simulator/data
docker compose -f compose.yaml -f compose.console.yaml \
  --profile apps --profile console up --build -d
```

Initialization generates local `.env` credentials and `.secrets/jwt` keys, preserving existing settings. Preparation creates missing auth/customer databases without resetting existing data. Do not copy a teammate's private keys or commit `.env`, `.secrets`, model artifacts or datasets.

`compose.console.yaml` limits Java memory for a small development VM; allow time for startup. It is not load-test sizing. Subsequent starts can use `up -d --no-build` with the same files/profiles when images are already built and code has not changed.

| Component | Local address |
| --- | --- |
| Frontend | http://localhost:5173 |
| Gateway | http://localhost:8080 by default; **8089 in the current workspace** |
| Gateway readiness | http://localhost:9090/actuator/health/readiness |
| RabbitMQ management | http://localhost:15672 |
| Transaction / risk / customer / auth | localhost ports 8081 / 8082 / 8083 / 8084 |
| Audit / notification | localhost ports 8085 / 8086 |
| ML liveness / readiness | http://localhost:8000/health and http://localhost:8000/ready |

If gateway port 8080 is occupied, set `GATEWAY_PORT=8089` in `.env` and rerun Compose. The Docker frontend proxy needs no change. CLI clients must use the selected host port; the separate Vite development proxy defaults to 8080. Simulator control is internal-only and accessed through the frontend/gateway.

### Login

Read passwords locally from `.env`; do not send them in the handoff document.

| Account | Password setting | Use |
| --- | --- | --- |
| `admin@bank.internal` | `BOOTSTRAP_ADMIN_PASSWORD` | Rules, customers, simulator; read-only reviews |
| `analyst1@bank.internal` | `BOOTSTRAP_ANALYST_PASSWORD` | Inspect, claim and close assigned reviews |
| `system@bank.internal` | `BOOTSTRAP_SYSTEM_PASSWORD` | Backend simulator/payment API identity; not the console operator |

RabbitMQ credentials are `RABBITMQ_USER` and `RABBITMQ_PASSWORD` in `.env`. Bootstrap password changes do not update accounts already stored in the database. The browser keeps tokens only in memory, so reloading signs out.

### Check startup

```bash
docker compose -f compose.yaml -f compose.console.yaml \
  --profile apps --profile console ps
curl -fsS http://localhost:5173/ -o /dev/null
for port in 9090 8081 8082 8083 8084; do
  curl -fsS "http://localhost:$port/actuator/health/readiness"
done
curl -fsS http://localhost:8000/health
curl -i http://localhost:8000/ready
docker compose exec -T --user rabbitmq rabbitmq rabbitmq-diagnostics -q ping
```

Expect Java readiness `UP`. ML `/health` 200 with `/ready` 503 is the expected missing-model state, even when Docker reports ML healthy: its healthcheck tests liveness only.

## 4. Enable the transaction and review flow

### Step A — Connect simulator data

Request the ML team's held-out test data and agreed feature contract. Place these files under `simulator/data/`:

- `feature_schema.json`: an object with a `features` array of 1–64 unique names, excluding labels.
- `sample_transactions.jsonl`: each row has exactly `id`, `amount`, `features`, `label`; unique sample IDs, positive amounts with at most two decimals, finite numeric feature values matching the schema, and integer label 0 or 1.
- Recommended `dataset_metadata.json`: source, license, test split and preparation assumptions.
- Optional `known_cases.json`: expected results and model/rules version pins. Required later for known-case acceptance, not basic sending.

See the [simulator README](../simulator/README.md) for exact formats and `prepare_sample.py` commands. Its example feature names are illustrative, not an agreed model contract. Do not substitute invented production samples or training rows.

The service loads data at startup. After adding or replacing data:

```bash
docker compose -f compose.yaml -f compose.console.yaml \
  --profile apps --profile console restart simulator-control
```

Sign in as ADMIN and confirm the simulator no longer reports “Dataset not connected”.

### Step B — Ensure customers exist

For a manual submission, choose an existing customer. Automatic runs use the documented C-0001 through C-1000 pool. Create missing pool customers using the provided script:

```bash
export SEED_USER=admin@bank.internal
read -r -s -p 'Local admin password: ' SEED_PASSWORD
echo
export SEED_PASSWORD
# Use 8080 on a default installation, or the GATEWAY_PORT selected in .env.
python3 simulator/seed_customers.py --gateway http://localhost:8089 --count 1000
unset SEED_PASSWORD
```

This creates missing customers and leaves existing records unchanged. These are simulation customer identities, not a real customer import.

### Step C — Configure decision rules

Log in as ADMIN, open the decision-rules screen and save the agreed `probabilityThreshold` and `uncertaintyThreshold`, each finite and within [0,1]. Confirm an active rules version appears. No recommended calibrated values are bundled; obtain them from the ML/business owners.

With data, customers and active rules configured, transactions can be submitted **before real model integration**. An unavailable ML service produces a persisted `REVIEW/FALLBACK` with null scores/model version. This exercises the review path; it is not a fraud prediction. With no rules, evaluation instead returns recoverable 503.

### Step D — Configure review closure

Agree a vocabulary of exact comments without personal data. Set `REVIEW_ALLOWED_COMMENTS` in `.env` to a comma-separated list of those approved phrases. Each phrase must also satisfy the console's minimum 10-character requirement; do not put commas inside a phrase.

Recreate risk-service so the changed environment is applied:

```bash
docker compose -f compose.yaml -f compose.console.yaml \
  --profile apps --profile console up -d --no-deps risk-management-service
```

Log in as ANALYST, claim the review, and close it with `APPROVED` or `REJECTED` and an exact permitted comment. ADMIN cannot claim or close cases. Confirm the transaction becomes `FINALIZED` through RabbitMQ. Review-only publication/consumption is already enabled; do not enable all pending event types as a shortcut.

### Step E — Connect the real model

The ML team must deliver model/preprocessing/uncertainty artifacts, version, feature names/types/order, dependencies, loading instructions and reference input/output examples. A then implements the trusted adapter and adds required image dependencies; merely copying a model file is insufficient.

The current Compose mount is `services/ml-service/models/` → `/models` read-only. Set `MODEL_ADAPTER` in `.env` to the implemented `module:factory`, rebuild/recreate `ml-service`, and verify `/ready` returns 200. See the [ML adapter contract](../services/ml-service/README.md). No training runs belong in this service.

Validate reference scores and known cases against the active model/rules versions before claiming scoring correctness. A version mismatch is UNVERIFIED. Existing fallback transactions retain their original result on replay; use a new transaction/key for a new prediction after model activation.

## 5. Small acceptance walkthrough

1. ADMIN logs in; dataset and active rules are visible; the chosen customer exists.
2. Send one transaction. Before model delivery, expect REVIEW/FALLBACK; after delivery, use a supplied reference case and verify its expected decision.
3. Replay identical ID, body and `Idempotency-Key`: expect the original response. Conflicting content must return 409.
4. For a review, ANALYST claims and closes it; confirm transaction `FINALIZED` and final review metadata. Evaluation replay must still preserve the original evaluation response.
5. Run a short bounded simulation after the customer pool is prepared; inspect errors, replay comparisons and saved report. This is functional verification, not a benchmark or model-quality evaluation.

The existing isolated check is `python3 scripts/verify_http_integration.py --review-only --console`. It uses temporary synthetic data and a deterministic test-only adapter, not the production model. On a small Docker VM, stop the normal application containers before running that isolated stack, then restore them. Historical passing checks are documented in the console guide; they were not rerun merely to write this handoff.

## 6. Troubleshooting and remaining scope

| Symptom | Check / next action |
| --- | --- |
| Send/run button disabled | ADMIN role, simulator dataset readiness and SYSTEM configuration; restart control after data changes |
| Evaluation 503 | Active rules first, then auth/customer/risk availability and service logs; retry recoverable failures with the same key/body |
| Every new decision is REVIEW/FALLBACK | ML readiness, adapter loading and artifacts; the fallback is deliberate |
| Unknown customer 422 | Create/select the intended customer ID |
| Review closure rejected | Assigned ANALYST identity, exact allowed comment, configured policy and case state |
| Review closed but transaction not FINALIZED | Risk/transaction logs, relay/consumer settings and `transaction-review.q` / `transaction-review.dlq` in RabbitMQ |
| Login fails on an existing volume | Use existing account credentials; changing bootstrap settings is not a password reset |
| Gateway fails to bind | Choose a free `GATEWAY_PORT`; update CLI URL, then recreate gateway |

Inspect logs with `docker compose logs --tail=100 <service>`. Stop without deleting data using:

```bash
docker compose -f compose.yaml -f compose.console.yaml \
  --profile apps --profile console stop
```

Do not use `down -v` to troubleshoot: it removes persistent volumes. Preserve the configured RabbitMQ hostname on an existing broker volume.
