"""Deterministic routing fixture for the three synthetic team-demo rows."""
from app.predictor import Scores


class DemoPredictor:
    model_version = "synthetic-team-demo-v1"
    feature_names = tuple(f"V{i}" for i in range(1, 29)) + ("Amount",)

    def predict(self, features):
        # V1 is a scenario selector in this fixture only.
        scores = {-1.0: (0, 0.10, 0.05), 1.0: (1, 0.95, 0.05), 0.0: (0, 0.40, 0.75)}
        return Scores(*scores[features["V1"]])


def load(model_path):
    return DemoPredictor()
