package ma.antifraud.risk;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import ma.antifraud.outbox.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class OutboxConfiguration {
    @Bean
    OutboxWriter outboxWriter(JdbcTemplate jdbc, JsonMapper json) {
        return new OutboxWriter(jdbc, json);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "outbox.enabled", havingValue = "true")
    @EnableScheduling
    static class RelayConfiguration {
        @Bean(destroyMethod = "destroy")
        CachingConnectionFactory outboxConnectionFactory(
                @Value("${outbox.rabbit.host}") String host, @Value("${outbox.rabbit.port}") int port,
                @Value("${outbox.rabbit.username}") String username, @Value("${outbox.rabbit.password}") String password,
                @Value("${outbox.rabbit.virtual-host}") String virtualHost,
                @Value("${outbox.rabbit.connection-timeout}") Duration connectionTimeout) {
            if (username.isBlank() || password.isBlank() || connectionTimeout.toMillis() < 1) {
                throw new IllegalArgumentException("RabbitMQ credentials and positive connection timeout required");
            }
            var connection = new CachingConnectionFactory(host, port);
            connection.setUsername(username);
            connection.setPassword(password);
            connection.setVirtualHost(virtualHost);
            connection.setConnectionTimeout(Math.toIntExact(connectionTimeout.toMillis()));
            connection.getRabbitConnectionFactory().setChannelRpcTimeout(Math.toIntExact(connectionTimeout.toMillis()));
            return connection;
        }

        @Bean
        ConfirmedPublisher outboxPublisher(CachingConnectionFactory outboxConnectionFactory,
                @Value("${outbox.exchange}") String exchange,
                @Value("${outbox.confirm-timeout}") Duration timeout) {
            return new RabbitConfirmedPublisher(outboxConnectionFactory, exchange, timeout);
        }

        @Bean
        OutboxRelay outboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                ConfirmedPublisher publisher, MeterRegistry metrics,
                @Value("${outbox.batch-size}") int batchSize,
                @Value("${outbox.transaction-timeout-seconds}") int transactionTimeout,
                @Value("${outbox.routing-keys:}") String routingKeys) {
            var keys = routingKeys.isBlank() ? List.<String>of()
                : Arrays.stream(routingKeys.split(",", -1)).map(String::strip).toList();
            return new OutboxRelay(jdbc, transactions, publisher, metrics, batchSize, transactionTimeout, keys);
        }

        @Bean
        OutboxJobs outboxJobs(OutboxRelay relay, @Value("${outbox.retention-days}") int retentionDays) {
            return new OutboxJobs(relay, retentionDays);
        }
    }
}
