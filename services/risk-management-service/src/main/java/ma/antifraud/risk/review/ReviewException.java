package ma.antifraud.risk.review;

/** Application errors mapped by the authenticated HTTP error adapter. */
public final class ReviewException extends RuntimeException {
    public enum Code { NOT_FOUND, CASE_CLOSED, ALREADY_CLAIMED, NOT_ASSIGNED, NOT_OWNER, CONFLICT,
        INVALID_COMMENT, COMMENT_POLICY_UNAVAILABLE }
    private final Code code;

    public ReviewException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code code() { return code; }
}
