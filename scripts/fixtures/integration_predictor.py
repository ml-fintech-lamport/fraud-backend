"""HTTP integration fixture only. Never loaded by normal Compose or used as a trained model."""
from app.predictor import Scores


class Predictor:
    model_version = "integration-fixture-not-trained"
    feature_names = ("probability", "uncertainty")

    def predict(self, features):
        probability = features["probability"]
        return Scores(int(probability >= 0.5), probability, features["uncertainty"])


def load(model_path):
    return Predictor()
