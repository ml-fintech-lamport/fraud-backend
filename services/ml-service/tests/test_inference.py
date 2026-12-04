import unittest
from fastapi.testclient import TestClient
from app.main import create_app
from app.predictor import Scores


class ReferenceAdapter:
    """Test-only fixture, never a production fraud model."""
    model_version = "test-v1"
    feature_names = ("V1", "Amount")

    def predict(self, features):
        assert list(features) == list(self.feature_names)
        return Scores(prediction=1, probability=0.47, uncertainty=0.31)


class InferenceSmokeTest(unittest.TestCase):
    def test_missing_model_stays_live_but_cannot_predict(self):
        with TestClient(create_app()) as client:
            self.assertEqual(client.get("/health").status_code, 200)
            self.assertEqual(client.get("/ready").status_code, 503)
            self.assertEqual(client.post("/predict", json={"transaction_id": "tx-1", "features": {"Amount": 1}}).status_code, 503)

    def test_contract_validation_and_prediction(self):
        with TestClient(create_app(ReferenceAdapter())) as client:
            response = client.post("/predict", headers={"X-Trace-Id": "trace-test"}, json={
                "transaction_id": "tx-1", "features": {"Amount": 1250, "V1": -1.35}})
            self.assertEqual(response.status_code, 200)
            self.assertEqual(response.json()["uncertainty"], 0.31)
            self.assertEqual(response.json()["model_version"], "test-v1")
            self.assertEqual(response.headers["X-Trace-Id"], "trace-test")
            self.assertEqual(client.get("/ready").status_code, 200)
            self.assertEqual(client.post("/predict", json={"transaction_id": "tx-1", "features": {"wrong": 1}}).status_code, 422)
            self.assertIn("ml_predictions_total", client.get("/metrics").text)
