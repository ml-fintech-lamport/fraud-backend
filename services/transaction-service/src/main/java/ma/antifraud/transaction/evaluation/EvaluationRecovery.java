package ma.antifraud.transaction.evaluation;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "transaction.recovery.enabled", havingValue = "true")
class EvaluationRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(EvaluationRecovery.class);
    private final TransactionEvaluationService evaluations;
    private final Duration retryDelay;

    EvaluationRecovery(TransactionEvaluationService evaluations,
            @Value("${transaction.recovery.retry-delay}") Duration retryDelay) {
        if (retryDelay.toMillis() < 1) throw new IllegalArgumentException("Recovery retry delay must be positive");
        this.evaluations = evaluations;
        this.retryDelay = retryDelay;
    }

    @Scheduled(fixedDelayString = "${transaction.recovery.poll-interval}",
               initialDelayString = "${transaction.recovery.poll-interval}")
    void recover() {
        try {
            evaluations.recoverOne(retryDelay);
        } catch (EvaluationException ex) {
            LOG.warn("Pending transaction recovery deferred ({})", ex.code());
        }
    }
}
