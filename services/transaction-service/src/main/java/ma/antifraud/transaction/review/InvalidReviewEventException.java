package ma.antifraud.transaction.review;

/** Permanent contract/state failure. Messages contain no original payload or personal data. */
public final class InvalidReviewEventException extends RuntimeException {
    public InvalidReviewEventException(String reason) { super(reason); }
}
