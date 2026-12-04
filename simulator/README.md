# Transaction simulator

Implements the supplied **Conception – Simulateur de transactions et console frontend** specification against the current HTTP contract. This is an external payment-system simulator, not model training or a payment processor. The three CLI entry points use Python 3.12's standard library only. The control API separately depends on FastAPI and PyJWT.

## Data handoff — required, not bundled

The ML team must supply a **held-out test split**, trained-model feature contract and known-case expectations. No real dataset or fabricated production samples are included. The `scripts/verify_http_integration.py --console` scenario uses explicitly synthetic test-only fixtures in its temporary directory; those are transport checks, never model-quality evidence.

Place the following under ignored `simulator/data/`:

- `feature_schema.json`: `{"features":["V1","V2","Amount"]}`. This small loader schema is the implemented handoff proposal; confirm names/types/order with the ML team. Between 1 and 64 distinct feature names; no label/class column.
- `sample_transactions.jsonl`: each line has exactly `id`, `amount`, `features`, `label`. `label` is integer 0 or 1; feature keys exactly match the schema and all values are finite numbers. Amounts are positive, at most two decimal places. Sample IDs are unique. These must be real held-out rows.
- Optional `dataset_metadata.json`: source citation, verified license, split, preparation seed and customer-assignment assumption. Prepared samples include this file; source metadata is copied into reports.
- Optional `known_cases.json`: `modelVersion`, `rulesVersion`, and a `cases` array. Each case has a unique `id`, an existing `sampleId`, optional `title`/`customerId`/`currency`, a `kind`, and an `expected` object containing result fields such as `httpStatus`, `decision`, `reason` or `error`.

Known-case kinds: `sample`, `replay`, `conflict`, `invalid-currency`, `invalid-features`, `unknown-customer`. The control API checks the active rules version with the caller's ADMIN token, then submits evaluations with SYSTEM. Model/rule mismatches produce **UNVERIFIED**, not FAIL. Model-dependent `sample` cases need both version pins. CLI runs need `--rules-version` to assert the current version; exit codes are 0 all PASS, 1 any FAIL, 2 any UNVERIFIED. An absent known-case file leaves the case list empty.

The document's `CUSTOMER_UNVERIFIED` behavior is not implemented by the existing backend. No suspended/closed-customer outcome is invented by this simulator. The `unknown-customer` recipe uses `C-9999`; verify it is absent in the target environment.

## Prepare and seed

From the repository root:

```bash
python3 simulator/prepare_sample.py --input /path/to/held-out-test.csv \
  --schema /path/to/feature_schema.json --exclude Time \
  --n-legit 2000 --n-fraud 200 --held-out-test \
  --source 'ML-team-supplied dataset citation' --license 'Verified dataset license'

# Supply credentials locally; never commit them or put them in command-line flags.
export SEED_USER=admin@bank.internal
# Set SEED_PASSWORD from your local administrator credentials.
python3 simulator/seed_customers.py --count 1000
```

Preparation uses seeded reservoir sampling independently for each class. It does not download, scrape, generate features, train, calibrate, or verify the supplier's train/test split. It refuses missing columns, invalid amounts/features and insufficient class counts. The customer pool C-0001..C-1000 is a documented simulation assumption. Seeding looks up each ID, creates only missing customers, stops on unexpected errors and never modifies existing customers.

## Run

```bash
export SIM_USER=system@bank.internal
# Set SIM_PASSWORD from your local SYSTEM credentials.
python3 simulator/simulator.py --dry-run
python3 simulator/simulator.py --scenario custom --rate 5 --duration 60 \
  --fraud-ratio .02 --duplicate-ratio .02 --seed 1 --metrics-port 9107
python3 simulator/simulator.py send --customer C-0001 --sample-id 17
python3 simulator/simulator.py send --customer C-0001 --amount 1250 --profile fraud
python3 simulator/simulator.py send --known-case supplied-case-id --rules-version 1
python3 simulator/simulator.py known-cases --rules-version 1
```

Defaults: gateway `http://localhost:8080`, data `simulator/data`, report `simulator/report.json`. Override with CLI flags or `SIM_GATEWAY_URL`/`SIM_DATA_DIR`. Tokens/passwords are never printed. Dry-run shows three outgoing requests without authenticating, sending labels or contacting the platform.

A manual `SAMPLE` request chooses an existing row. `CUSTOM` accepts a JSON file via `--features-file` and always has UNKNOWN truth. Amount overrides align the `Amount` feature when present and invalidate ground truth. No label, source row ID, expected decision or admin token is sent to `/transactions/evaluate`. Idempotency uses the actual **`Idempotency-Key` header**, not the obsolete body field in the design example.

Automatic traffic uses a fixed schedule and bounded worker capacity, not response-driven pacing. When capacity is full it counts late/dropped schedules rather than building an unbounded backlog. `duplicateRatio` is the fraction of original successful submissions repeated with the identical ID/body/header; these replay requests add traffic beyond the nominal original-request rate. Gateway quotas are always honored: 429s are recorded, never bypassed or automatically retried. Login renewal is serialized and one 401 replay retains the same transaction ID/body.

`normal`: 60 s at 5 original req/s, 2% fraud. `spike`: 30 s normal, 20 s at 30% fraud, 30 s recovery. `load`: 20 s each at 10/50/150 req/s; requires `SIM_ALLOW_LOAD=true` **and** `SIM_MAX_RATE=150`. `demo`: 30 s normal, 20 s spike, 30 s external ML outage, 30 s recovery. The phase text tells the operator when to stop/restart ML; neither the CLI nor browser runs Docker/Kubernetes commands. These are proposed demonstration schedules, not performance benchmarks.

Reports keep HTTP/error counts, fraud/legitimate verdicts, review/fallback rates, duplicate comparisons, late/dropped schedules, last 20 results, and instance counts from `X-Served-By`. Missing instance headers are `unreported`, never fabricated. Latency percentiles use a bounded last-10,000-response window; cumulative histograms/counts cover the full process. Duplicate responses are counted as requests but excluded from the confusion matrix. Manual submissions have separate metrics. The CLI metrics listener binds localhost only; control metrics stay on the internal service port.

Ctrl-C stops scheduling and drains finite-timeout requests before saving the report. This is a functional simulation tool, not P4's k6 suite or ML statistical validation.

## Control API and console

See [console operation](../docs/SIMULATOR_CONSOLE.md). The service shares these modules; a server restart ends an in-memory execution, preserves already submitted transactions, and presents its saved run as INTERRUPTED. One worker process/replica is required until a shared run coordinator is designed.
