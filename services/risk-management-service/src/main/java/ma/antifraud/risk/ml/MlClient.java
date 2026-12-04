package ma.antifraud.risk.ml;

import java.util.Optional;
import ma.antifraud.risk.assessment.AssessmentRequest;
import ma.antifraud.risk.domain.DecisionEngine.Prediction;

@FunctionalInterface
public interface MlClient {
    /** Empty only when inference is unavailable; contract errors must not become valid predictions. */
    Optional<Prediction> predict(AssessmentRequest request, String traceId);
}
