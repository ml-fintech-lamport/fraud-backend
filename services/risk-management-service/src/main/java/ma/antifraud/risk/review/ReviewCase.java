package ma.antifraud.risk.review;

import java.time.Instant;

/** Local application view; shared HTTP DTO contracts remain pending. */
public record ReviewCase(long id, String transactionId, Status status, String assignedAnalyst,
        FinalDecision finalDecision, String comment, Instant openedAt, Instant closedAt) {
    public enum Status { OPEN, CLOSED }
    public enum FinalDecision { APPROVED, REJECTED }
}
