# ML inference service — Person A

A owns this FastAPI service. The ML team owns training, calibration and the uncertainty method. This service never trains or invents an uncertainty score.

## Available endpoints

| Endpoint | Behavior |
| --- | --- |
| `POST /predict` | Validates numeric features, applies the loaded adapter, returns model output; 422 for a schema mismatch, 503 if unavailable or inference fails |
| `GET /health` | Process liveness, independent of model readiness |
| `GET /ready` | 200 with version only after loading; otherwise 503 |
| `GET /metrics` | Prometheus inference counts, latency and uncertainty histogram |
| `/docs`, `/openapi.json` | Internal API documentation |

Request: `{"transaction_id":"tx-1","features":{"V1":-1.35,"Amount":1250}}`. These feature names are illustrative; the adapter supplies the actual schema. Response fields: `transaction_id`, `prediction`, `probability`, `uncertainty`, `model_version`, `inference_ms`.

An invalid/missing `X-Trace-Id` is replaced; the response carries the resulting ID. Validation errors omit raw input values. Numeric values must be finite. Service operations should remain on the internal network; the local Compose mapping is loopback-only.

## Proposed trained-artifact adapter contract

This adapter boundary is a starting point to confirm with the ML team, not a change to their training pipeline.

- `MODEL_ADAPTER` is a trusted installed `module:factory`, for example `app.adapters.delivered_model:load`. It is configuration, never accepted from an HTTP request. No concrete production adapter is bundled yet.
- `MODEL_PATH` is passed to the factory (default `/models`). The factory loads the approved preprocessing, model and uncertainty artifacts once and returns an object implementing `app.predictor.Predictor`.
- The object supplies a nonempty `model_version`, unique ordered `feature_names`, and `predict(features) -> Scores`.
- `Scores` contains binary `prediction`, calibrated fraud `probability` and validated `uncertainty`, both scores in [0,1]. Apply the ML team's preprocessing and uncertainty artifacts here; never fit or retrain.
- Feature keys must exactly match the adapter schema. The service orders the mapping before invocation. Calls are serialized conservatively until adapter thread safety is established; scale with replicas meanwhile.
- A missing/broken adapter leaves liveness up and readiness down. Loading is retried on restart, not on every request. Exceptions return a generic 503 without exposing model inputs or artifact paths.

Deliver the model version, feature schema, reference input/output examples, dependencies and artifact-access instructions with the handoff. A can then implement a local-artifact or MLflow loader without changing `/predict`. Add the concrete adapter under `app/` and its dependencies to the image; do not mount executable modules from untrusted uploads.

No database and no APPROVE/BLOCK/REVIEW thresholds belong here. Those decisions remain in risk-management-service. Models go in the ignored `models/` directory or an approved external artifact store.

## Configuration

| Variable | Meaning |
| --- | --- |
| `MODEL_ADAPTER` | Empty until a real loader is supplied; `module:factory` thereafter |
| `MODEL_PATH` | Artifact location passed to the loader; container default `/models` |

Install and run instructions are in the root README. `requirements-dev.txt` adds only the HTTP client needed by the two unittest smoke tests. Training packages are intentionally absent until the delivered model requires them.
