package com.fraud.platform.customer_service.profile;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "customer.profile.consumer-enabled", havingValue = "true")
public class ProfileListener {
    private static final Logger log = LoggerFactory.getLogger(ProfileListener.class);
    private final ProfileUpdates profiles;
    private final JsonMapper json;
    private volatile boolean stopping;

    public ProfileListener(ProfileUpdates profiles, JsonMapper json) {
        this.profiles = profiles;
        this.json = json;
    }

    @EventListener(ContextClosedEvent.class)
    public void stop() { stopping = true; }

    @RabbitListener(queues = "${customer.profile.queue}", ackMode = "AUTO")
    public void receive(Message message) {
        var event = EvaluatedTransaction.read(message.getBody(), json);
        try (var ignored = MDC.putCloseable("traceId", event.traceId())) {
            long delay = 1000;
            while (!stopping) {
                try {
                    profiles.apply(event);
                    return; // Transaction committed before the container acknowledges delivery.
                } catch (DataAccessException | TransactionException ex) {
                    log.warn("Profile update pending for event {}. Retrying in {} ms", event.eventId(), delay);
                    try { Thread.sleep(delay); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new ImmediateRequeueAmqpException("Profile listener interrupted");
                    }
                    delay = Math.min(30000, delay * 2);
                }
            }
            throw new ImmediateRequeueAmqpException("Profile listener stopping");
        }
    }
}
