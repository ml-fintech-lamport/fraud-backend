package ma.antifraud.transaction.evaluation;

/** Required existence check, independent of optional customer profile enrichment. */
@FunctionalInterface
public interface CustomerLookup {
    enum Result { FOUND, NOT_FOUND, UNAVAILABLE }
    Result lookup(String customerId, String traceId);
}
