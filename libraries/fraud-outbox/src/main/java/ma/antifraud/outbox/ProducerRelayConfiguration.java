package ma.antifraud.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;

/** Opt-in relay for producers exposing the outbox_relay_events view. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "outbox.relay.enabled", havingValue = "true")
@EnableScheduling
public class ProducerRelayConfiguration {
    @Bean
    OutboxRelay producerRelay(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            CachingConnectionFactory connection, MeterRegistry registry,
            @Value("${outbox.exchange:fraud.events}") String exchange) {
        var publisher = new RabbitConfirmedPublisher(connection, exchange, Duration.ofSeconds(5));
        return OutboxRelay.forProducerView(jdbc, transactions, publisher, registry, 50);
    }

    @Bean
    Poller producerPoller(OutboxRelay relay) { return new Poller(relay); }

    record Poller(OutboxRelay relay) {
        @Scheduled(fixedDelayString = "${outbox.relay.interval-ms:1000}")
        public void publish() { relay.relayBatch(); }
    }
}
