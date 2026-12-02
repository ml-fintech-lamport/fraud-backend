package ma.antifraud.risk.ml;

/** Safe message only: never expose the upstream response body or transaction features. */
public final class MlContractException extends RuntimeException {
    public MlContractException(String message) {
        super(message);
    }
}
