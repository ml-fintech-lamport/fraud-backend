package ma.antifraud.transaction.review;

import java.time.Duration;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.util.backoff.ExponentialBackOff;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "transaction.review.enabled", havingValue = "true")
public class ReviewConsumerConfiguration {
    @Bean(destroyMethod = "destroy")
    CachingConnectionFactory reviewConnectionFactory(
            @Value("${transaction.review.rabbit.host}") String host,
            @Value("${transaction.review.rabbit.port}") int port,
            @Value("${transaction.review.rabbit.username}") String username,
            @Value("${transaction.review.rabbit.password}") String password,
            @Value("${transaction.review.rabbit.virtual-host}") String virtualHost) {
        if (username.isBlank() || password.isBlank()) throw new IllegalArgumentException("Review broker credentials required");
        var factory = new CachingConnectionFactory(host, port);
        factory.setUsername(username); factory.setPassword(password); factory.setVirtualHost(virtualHost);
        factory.setConnectionTimeout(3000);
        factory.getRabbitConnectionFactory().setChannelRpcTimeout(3000);
        return factory;
    }

    @Bean
    ReviewMessageListener reviewMessageListener(ReviewCompletionService service, JsonMapper json,
            @Value("${transaction.review.retry-initial:1s}") Duration initial,
            @Value("${transaction.review.retry-max:30s}") Duration maximum) {
        return new ReviewMessageListener(service, json, initial, maximum);
    }

    @Bean
    public SimpleMessageListenerContainer reviewContainer(CachingConnectionFactory reviewConnectionFactory,
            ReviewMessageListener listener, @Value("${transaction.review.queue}") String queue) {
        if (queue.isBlank()) throw new IllegalArgumentException("Review queue required");
        var container = new SimpleMessageListenerContainer(reviewConnectionFactory);
        container.setQueueNames(queue);
        container.setMessageListener(listener);
        container.setAcknowledgeMode(AcknowledgeMode.AUTO);
        container.setPrefetchCount(1);
        container.setConcurrentConsumers(1);
        container.setDefaultRequeueRejected(true);
        container.setAutoDeclare(false);
        container.setMissingQueuesFatal(false);
        var recovery = new ExponentialBackOff(1000, 2);
        recovery.setMaxInterval(30000);
        container.setRecoveryBackOff(recovery);
        return container;
    }

    @Bean
    ShutdownReviewListener shutdownReviewListener(ReviewMessageListener listener) {
        return new ShutdownReviewListener(listener);
    }

    static class ShutdownReviewListener {
        private final ReviewMessageListener listener;
        ShutdownReviewListener(ReviewMessageListener listener) { this.listener = listener; }
        @EventListener(ContextClosedEvent.class)
        public void onClose() { listener.stop(); }
    }
}
