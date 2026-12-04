package ma.antifraud.risk.domain;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static ma.antifraud.risk.domain.DecisionEngine.*;

class DecisionEngineTest {
    private final DecisionEngine engine = new DecisionEngine();
    private final Rules rules = new Rules(1, 0.8, 0.25);

    @Test
    void uncertaintyHasPriorityAndThresholdBoundariesAreExplicit() {
        assertEquals(new Outcome(Decision.REVIEW, Reason.HIGH_UNCERTAINTY), decide(0.99, 0.26));
        assertEquals(new Outcome(Decision.REVIEW, Reason.HIGH_UNCERTAINTY), decide(0.47, 0.31));
        assertEquals(new Outcome(Decision.BLOCK, Reason.HIGH_PROBABILITY), decide(0.8, 0.25));
        assertEquals(new Outcome(Decision.APPROVE, Reason.LOW_RISK), decide(0.79, 0.25));
    }

    @Test
    void unavailablePredictionFallsBackButInvalidScoresAreNeverAccepted() {
        assertEquals(new Outcome(Decision.REVIEW, Reason.FALLBACK), engine.decide(Optional.empty(), rules));
        assertThrows(IllegalArgumentException.class, () -> new Prediction(Double.NaN, 0.1, "v1", 1));
        assertThrows(IllegalArgumentException.class, () -> new Rules(1, 1.1, 0.25));
    }

    private Outcome decide(double probability, double uncertainty) {
        return engine.decide(Optional.of(new Prediction(probability, uncertainty, "test-v1", 12)), rules);
    }
}
