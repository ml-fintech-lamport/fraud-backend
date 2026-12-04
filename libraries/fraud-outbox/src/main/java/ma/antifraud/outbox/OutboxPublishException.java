package ma.antifraud.outbox;

/** Safe status only; do not attach upstream exceptions that can include message bodies. */
public final class OutboxPublishException extends RuntimeException {
    public OutboxPublishException(String message) { super(message); }
}
