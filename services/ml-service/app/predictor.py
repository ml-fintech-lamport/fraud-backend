"""Runtime adapter boundary. No training or uncertainty method is implemented here."""
from dataclasses import dataclass
from importlib import import_module
from typing import Protocol


@dataclass(frozen=True)
class Scores:
    prediction: int
    probability: float
    uncertainty: float


class Predictor(Protocol):
    model_version: str
    feature_names: tuple[str, ...]

    def predict(self, features: dict[str, float]) -> Scores:
        """Apply the supplied preprocessing/model/uncertainty artifacts; never train."""
        ...


def load_predictor(adapter: str, model_path: str) -> Predictor:
    """Load a trusted, installed module:factory once; factory receives MODEL_PATH."""
    module_name, separator, factory_name = adapter.partition(":")
    if not separator or not module_name or not factory_name:
        raise ValueError("MODEL_ADAPTER must be module:factory")
    predictor = getattr(import_module(module_name), factory_name)(model_path)
    if not isinstance(predictor.model_version, str) or not predictor.model_version.strip():
        raise ValueError("Adapter must provide a model version")
    names = predictor.feature_names
    if not isinstance(names, (tuple, list)) or not names or any(not isinstance(n, str) or not n for n in names):
        raise ValueError("Adapter must provide ordered feature names")
    if len(names) != len(set(names)) or not callable(predictor.predict):
        raise ValueError("Invalid adapter contract")
    return predictor
