package ma.antifraud.transaction.evaluation;

/** Application failures mapped by the authenticated HTTP error adapter. */
public final class EvaluationException extends RuntimeException {
    public enum Code { CONFLICT, IN_PROGRESS, CUSTOMER_NOT_FOUND, CUSTOMER_UNAVAILABLE, RISK_UNAVAILABLE, INVALID_RISK_RESPONSE }
    private final Code code;

    public EvaluationException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code code() { return code; }
}
