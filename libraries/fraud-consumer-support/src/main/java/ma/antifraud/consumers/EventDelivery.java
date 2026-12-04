package ma.antifraud.consumers;

import java.util.function.Consumer;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class EventDelivery {
    private final JsonMapper json;
    private volatile boolean stopping;
    public EventDelivery(JsonMapper json) { this.json = json; }

    @EventListener(ContextClosedEvent.class)
    public void stop() { stopping = true; }

    public void receive(Message message, Consumer<EventEnvelope> handler) {
        var event = EventEnvelope.read(message, json);
        try (var ignored = MDC.putCloseable("traceId", event.traceId())) {
            long delay = 1000;
            while (!stopping) {
                try {
                    handler.accept(event);
                    return;
                } catch (DataAccessException | TransactionException ex) {
                    LoggerFactory.getLogger(getClass()).warn("Database unavailable for event {}, retry in {} ms", event.id(), delay);
                    try { Thread.sleep(delay); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new ImmediateRequeueAmqpException("Listener interrupted");
                    }
                    delay = Math.min(30000, delay * 2);
                }
            }
            throw new ImmediateRequeueAmqpException("Listener shutting down");
        }
    }
}
