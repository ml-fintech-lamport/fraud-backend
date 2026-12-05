package ma.antifraud.outbox;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "TEST_RABBIT_HOST", matches = ".+")
class RabbitConfirmedPublisherTest {
    @Test
    void confirmsPersistentJsonAndRejectsUnroutablePublication() throws Exception {
        var factory = new CachingConnectionFactory(System.getenv("TEST_RABBIT_HOST"),
            Integer.parseInt(System.getenv().getOrDefault("TEST_RABBIT_PORT", "5672")));
        factory.setUsername(System.getenv("TEST_RABBIT_USER"));
        factory.setPassword(System.getenv("TEST_RABBIT_PASSWORD"));
        factory.setVirtualHost(System.getenv().getOrDefault("TEST_RABBIT_VHOST", "fraud"));
        factory.setConnectionTimeout(1000);
        String exchange = "outbox.check." + UUID.randomUUID();
        String queue = exchange + ".q";
        var publisher = new RabbitConfirmedPublisher(factory, exchange, Duration.ofSeconds(2));
        var channel = factory.createConnection().createChannel(false);
        try {
            // Only the test provisions topology. Production code has no RabbitAdmin/declarations.
            channel.exchangeDeclare(exchange, "topic", true);
            channel.queueDeclare(queue, true, false, false, null);
            channel.queueBind(queue, exchange, "test.created");
            var id = UUID.randomUUID();
            String json = "{\"event_id\":\"" + id + "\",\"type\":\"TestCreated\"}";
            var event = new PendingEvent(1, id, "test.created", json);
            publisher.publish(event);
            var received = channel.basicGet(queue, true);
            assertNotNull(received);
            assertEquals(json, new String(received.getBody(), StandardCharsets.UTF_8));
            assertEquals(id.toString(), received.getProps().getMessageId());
            assertEquals(2, received.getProps().getDeliveryMode());
            assertEquals("application/json", received.getProps().getContentType());
            assertFalse(received.getProps().getHeaders().containsKey("__TypeId__"));
            // RabbitMQ ACKs an unroutable mandatory publication, but also returns it: that is failure.
            assertThrows(OutboxPublishException.class,
                () -> publisher.publish(new PendingEvent(2, UUID.randomUUID(), "no.binding", json)));
            channel.queueBind(queue, exchange, "no.binding");
            publisher.publish(new PendingEvent(2, id, "no.binding", json));
            assertEquals(id.toString(), channel.basicGet(queue, true).getProps().getMessageId());
        } finally {
            try { channel.queueDelete(queue); channel.exchangeDelete(exchange); channel.close(); }
            finally { factory.destroy(); }
        }
    }
}
