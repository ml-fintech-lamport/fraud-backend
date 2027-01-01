package ma.antifraud.transaction.client;

import java.time.Duration;
import jakarta.validation.Validator;
import ma.antifraud.transaction.evaluation.*;
import ma.antifraud.transaction.web.TransactionController.EvaluateBody;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class EvaluationConfiguration {
    @Bean
    ApplicationRunner warmEvaluationEndpoint(JsonMapper json, Validator validator, BackendClients clients) {
        return args -> {
            validator.getConstraintsForClass(EvaluateBody.class);
            json.readerFor(EvaluateBody.class);
            json.readerFor(DecisionResponse.class);
            json.writerFor(DecisionResponse.class);
            clients.warmRiskConnection();
        };
    }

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
