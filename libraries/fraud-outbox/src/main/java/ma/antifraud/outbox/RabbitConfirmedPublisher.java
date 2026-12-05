package ma.antifraud.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

public final class RabbitConfirmedPublisher implements ConfirmedPublisher {
    private final RabbitTemplate rabbit;
    private final String exchange;
    private final Duration confirmTimeout;

    /** Supply a dedicated publisher connection factory, owned and closed by the host application. */
    public RabbitConfirmedPublisher(CachingConnectionFactory connection, String exchange, Duration confirmTimeout) {
        if (exchange == null || exchange.isBlank() || confirmTimeout.isNegative() || confirmTimeout.isZero()) {
            throw new IllegalArgumentException("Exchange and positive confirmation timeout required");
        }
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        rabbit = new RabbitTemplate(connection);
        rabbit.setMandatory(true);
        this.exchange = exchange;
        this.confirmTimeout = confirmTimeout;
    }

    @Override
    public void publish(PendingEvent event) {
        var properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(event.eventId().toString());
        var message = new Message(event.envelopeJson().getBytes(StandardCharsets.UTF_8), properties);
        // Attempt identity differs from event identity: late confirms must not satisfy a retry.
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        try {
            rabbit.send(exchange, event.routingKey(), message, correlation);
            var confirm = correlation.getFuture().get(confirmTimeout.toNanos(), TimeUnit.NANOSECONDS);
            if (!confirm.ack()) throw new OutboxPublishException("Broker did not confirm publication");
            if (correlation.getReturned() != null) throw new OutboxPublishException("Broker returned an unroutable event");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new OutboxPublishException("Publication interrupted");
        } catch (TimeoutException | ExecutionException | AmqpException ex) {
            throw new OutboxPublishException("Publication not confirmed");
        }
    }
}
