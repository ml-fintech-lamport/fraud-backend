package ma.antifraud.risk.assessment;

public final class RulesUnavailableException extends RuntimeException {
    public RulesUnavailableException() {
        super("No active decision rules configured");
    }
}
