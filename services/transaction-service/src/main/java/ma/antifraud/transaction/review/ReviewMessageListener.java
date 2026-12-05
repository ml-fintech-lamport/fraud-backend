package ma.antifraud.transaction.review;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageListener;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;

/** AUTO acknowledgement occurs only after accept() has committed. No sender Java type headers are used. */
public final class ReviewMessageListener implements MessageListener {
    private static final Logger log = LoggerFactory.getLogger(ReviewMessageListener.class);
    private final ReviewCompletionService service;
    private final JsonMapper json;
    private final long initialDelay;
    private final long maxDelay;
    private final AtomicBoolean stopping = new AtomicBoolean();

    public ReviewMessageListener(ReviewCompletionService service, JsonMapper json, Duration initial, Duration maximum) {
        if (initial.toMillis() < 1 || maximum.compareTo(initial) < 0 || maximum.toMillis() > 30000) {
            throw new IllegalArgumentException("Review retry delay must satisfy 1ms <= initial <= maximum <= 30s");
        }
        this.service = service; this.json = json;
        initialDelay = initial.toMillis(); maxDelay = maximum.toMillis();
    }

    public void stop() { stopping.set(true); }

    @Override
    public void onMessage(Message message) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        try {
            var event = ReviewCompleted.decode(message.getBody(), json);
            MDC.put("traceId", event.traceId());
            long delay = initialDelay;
            while (!stopping.get()) {
                try {
                    service.accept(event);
                    return;
                } catch (DataAccessException | TransactionException ex) {
                    // No DB transaction or connection is held while backing off. Keep the delivery unacknowledged.
                    log.warn("Review persistence unavailable; event_id={}, retry_delay_ms={}", event.eventId(), delay);
                    try { Thread.sleep(delay); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new ImmediateRequeueAmqpException("Review consumer interrupted");
                    }
                    delay = Math.min(maxDelay, delay * 2);
                }
            }
            throw new ImmediateRequeueAmqpException("Review consumer stopping");
        } catch (InvalidReviewEventException ex) {
            // Do not attach the original exception/message to container logs (it may contain payload data).
            log.warn("Review delivery rejected: {}", ex.getMessage());
            throw new AmqpRejectAndDontRequeueException("Invalid review completion");
        } finally {
            if (previous == null) MDC.clear(); else MDC.setContextMap(previous);
        }
    }
}
