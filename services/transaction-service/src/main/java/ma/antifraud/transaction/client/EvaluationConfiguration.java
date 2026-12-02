package ma.antifraud.transaction.client;

import java.time.Duration;
import ma.antifraud.transaction.evaluation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EvaluationConfiguration {
    @Bean
    TransactionEvaluationService transactionEvaluationService(TransactionStore store, BackendClients clients,
            @Value("${transaction.evaluation-lease}") Duration lease,
            @Value("${transaction.auth-timeout}") Duration timeout,
            @Value("${transaction.risk-timeout}") Duration riskTimeout) {
        if (lease.compareTo(timeout.multipliedBy(2).plus(riskTimeout).plusSeconds(1)) <= 0) {
            throw new IllegalArgumentException("Evaluation lease must exceed internal authentication and risk budgets");
        }
        return new TransactionEvaluationService(store, clients, clients, lease);
    }
}
