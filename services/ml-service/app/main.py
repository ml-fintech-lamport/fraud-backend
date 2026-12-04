import logging
import os
import re
import time
from contextlib import asynccontextmanager
from threading import Lock
from typing import Annotated, Literal
from uuid import uuid4

from fastapi import FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, Response
from prometheus_client import CollectorRegistry, Counter, Histogram, generate_latest, CONTENT_TYPE_LATEST
from pydantic import BaseModel, ConfigDict, Field

from app.predictor import Predictor, load_predictor

logger = logging.getLogger(__name__)
Number = Annotated[float, Field(strict=True, allow_inf_nan=False)]
Score = Annotated[float, Field(strict=True, ge=0, le=1, allow_inf_nan=False)]


class PredictRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    transaction_id: str = Field(min_length=1, max_length=100, pattern=r"^\S+$")
    features: dict[str, Number] = Field(min_length=1)


class PredictResponse(BaseModel):
    transaction_id: str
    prediction: Literal[0, 1]
    probability: Score
    uncertainty: Score
    model_version: str
    inference_ms: int = Field(ge=0)


def create_app(predictor: Predictor | None = None) -> FastAPI:
    registry = CollectorRegistry()
    calls = Counter("ml_predictions_total", "Prediction calls", ["outcome"], registry=registry)
    latency = Histogram("ml_inference_seconds", "Inference latency", registry=registry)
    uncertainty = Histogram("ml_uncertainty", "Model uncertainty", buckets=(0, .1, .25, .5, .75, 1), registry=registry)
    lock = Lock()  # Conservative until the delivered adapter's thread-safety is known.

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        app.state.predictor = predictor
        adapter = os.getenv("MODEL_ADAPTER", "")
        if predictor is None and adapter:
            try:
                app.state.predictor = load_predictor(adapter, os.getenv("MODEL_PATH", "/models"))
            except Exception as exc:
                # No paths, secrets, model inputs or exception messages in logs.
                logger.error("Model loading failed (%s); readiness stays false", type(exc).__name__)
        yield
        app.state.predictor = None

    app = FastAPI(title="Antifraud ML inference", version="0.1.0", lifespan=lifespan)

    @app.middleware("http")
    async def trace_request(request: Request, call_next):
        incoming = request.headers.get("X-Trace-Id", "")
        trace_id = incoming if re.fullmatch(r"[A-Za-z0-9_-]{1,64}", incoming) else str(uuid4())
        request.state.trace_id = trace_id
        response = await call_next(request)
        response.headers["X-Trace-Id"] = trace_id
        return response

    @app.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError):
        # Pydantic's default error payload includes raw input; do not echo features.
        errors = [{"loc": error["loc"], "type": error["type"]} for error in exc.errors()]
        return JSONResponse(status_code=422, content={"detail": errors})

    @app.get("/health")
    def health():
        return {"status": "UP"}

    @app.get("/ready")
    def ready():
        if app.state.predictor is None:
            raise HTTPException(503, "Model is not loaded")
        return {"status": "UP", "model_version": app.state.predictor.model_version}

    @app.get("/metrics", include_in_schema=False)
    def metrics():
        return Response(generate_latest(registry), media_type=CONTENT_TYPE_LATEST)

    @app.post("/predict", response_model=PredictResponse)
    def predict(payload: PredictRequest, request: Request):
        model = app.state.predictor
        if model is None:
            calls.labels("unavailable").inc()
            raise HTTPException(503, "Model is not loaded")
        if set(payload.features) != set(model.feature_names):
            calls.labels("invalid_features").inc()
            raise HTTPException(422, "Features do not match the model schema")
        started = time.perf_counter()
        try:
            ordered = {name: payload.features[name] for name in model.feature_names}
            with lock:
                result = model.predict(ordered)
            response = PredictResponse(
                transaction_id=payload.transaction_id,
                prediction=result.prediction,
                probability=result.probability,
                uncertainty=result.uncertainty,
                model_version=model.model_version,
                inference_ms=int((time.perf_counter() - started) * 1000),
            )
        except Exception as exc:
            calls.labels("error").inc()
            logger.error("Inference failed (%s), trace_id=%s", type(exc).__name__, request.state.trace_id)
            raise HTTPException(503, "Prediction unavailable") from None
        finally:
            latency.observe(time.perf_counter() - started)
        uncertainty.observe(response.uncertainty)
        calls.labels("success").inc()
        return response

    return app


app = create_app()
