package ma.antifraud.outbox;

@FunctionalInterface
public interface ConfirmedPublisher {
    /** Return only after positive confirmation and absence of a mandatory return. */
    void publish(PendingEvent event);
}
