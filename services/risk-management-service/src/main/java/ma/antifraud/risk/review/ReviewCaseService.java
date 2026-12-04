package ma.antifraud.risk.review;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import ma.antifraud.outbox.OutboxEvent;
import ma.antifraud.outbox.OutboxWriter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static ma.antifraud.risk.review.ReviewException.Code.*;

@Service
public class ReviewCaseService {
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final ReviewCommentPolicy comments;
    private final int maxPageSize;

    public ReviewCaseService(JdbcTemplate jdbc, OutboxWriter outbox, ReviewCommentPolicy comments,
            @Value("${risk.review.max-page-size}") int maxPageSize) {
        if (maxPageSize < 1) throw new IllegalArgumentException("Positive review page limit required");
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.comments = comments;
        this.maxPageSize = maxPageSize;
    }

    @PreAuthorize("hasAnyRole('ANALYST', 'ADMIN')")
    @Transactional(readOnly = true)
    public ReviewCase get(long id) {
        return find(id, false);
    }

    @PreAuthorize("hasAnyRole('ANALYST', 'ADMIN')")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public ReviewPage list(ReviewCase.Status status, int page, int size) {
        if (page < 0 || size < 1 || size > maxPageSize) throw new IllegalArgumentException("Invalid review pagination");
        String filter = status == null ? null : status.name();
        long count = jdbc.queryForObject("SELECT count(*) FROM review_cases WHERE (?::varchar IS NULL OR status = ?)",
            Long.class, filter, filter);
        var cases = jdbc.query("""
            SELECT * FROM review_cases WHERE (?::varchar IS NULL OR status = ?)
            ORDER BY opened_at DESC, id DESC LIMIT ? OFFSET ?
            """, (rs, row) -> review(rs), filter, filter, size, (long) page * size);
        return new ReviewPage(cases, page, size, count, count / size + (count % size == 0 ? 0 : 1));
    }

    @PreAuthorize("hasRole('ANALYST') and !hasRole('ADMIN')")
    @Transactional(timeout = 5)
    public ReviewCase claim(long id) {
        String analyst = analystSubject();
        var current = find(id, true);
        if (current.status() == ReviewCase.Status.CLOSED) throw new ReviewException(CASE_CLOSED);
        if (current.assignedAnalyst() != null) {
            if (!current.assignedAnalyst().equals(analyst)) throw new ReviewException(ALREADY_CLAIMED);
            return current;
        }
        return jdbc.queryForObject("UPDATE review_cases SET assigned_analyst = ? WHERE id = ? RETURNING *",
            (rs, row) -> review(rs), analyst, id);
    }

    @PreAuthorize("hasRole('ANALYST') and !hasRole('ADMIN')")
    @Transactional(timeout = 5)
    public ReviewCase close(long id, ReviewCase.FinalDecision decision, String comment, String incomingTraceId) {
        String analyst = analystSubject();
        if (decision == null) throw new IllegalArgumentException("Final decision is required");
        String normalized = ReviewCommentPolicy.normalize(comment);
        var current = find(id, true);
        if (current.assignedAnalyst() == null) throw new ReviewException(NOT_ASSIGNED);
        if (!current.assignedAnalyst().equals(analyst)) throw new ReviewException(NOT_OWNER);
        if (current.status() == ReviewCase.Status.CLOSED) {
            if (current.finalDecision() == decision && normalized.equals(current.comment())) return current;
            throw new ReviewException(CONFLICT);
        }
        // Replays above remain available after policy changes. New closures require explicit approval of the comment value.
        comments.requireAllowed(normalized);
        var closed = jdbc.queryForObject("""
            UPDATE review_cases SET status = 'CLOSED', final_decision = ?, comment = ?, closed_at = clock_timestamp()
            WHERE id = ? RETURNING *
            """, (rs, row) -> review(rs), decision.name(), normalized, id);
        String traceId = incomingTraceId != null && incomingTraceId.matches("[A-Za-z0-9_-]{1,64}")
            ? incomingTraceId : UUID.randomUUID().toString();
        // Provisional C05 envelope, consistent with existing risk events. No features or customer profile data.
        outbox.write(new OutboxEvent(UUID.randomUUID(), "review.completed", "review.completed", 1,
            closed.closedAt(), traceId, Map.of("transaction_id", closed.transactionId(), "case_id", closed.id(),
                "analyst_id", analyst, "final_decision", decision.name(), "comment", normalized)));
        return closed;
    }

    private ReviewCase find(long id, boolean lock) {
        if (id < 1) throw new IllegalArgumentException("Positive case ID required");
        return jdbc.query("SELECT * FROM review_cases WHERE id = ?" + (lock ? " FOR UPDATE" : ""),
            (rs, row) -> review(rs), id).stream().findFirst().orElseThrow(() -> new ReviewException(NOT_FOUND));
    }

    private static String analystSubject() {
        // The future JWT adapter must map verified sub to Authentication.name; never take identity from a request body.
        String subject = SecurityContextHolder.getContext().getAuthentication().getName();
        if (subject == null || subject.isBlank() || subject.length() > 100
                || subject.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw new IllegalArgumentException("Invalid analyst subject");
        }
        return subject;
    }

    private static ReviewCase review(ResultSet rs) throws SQLException {
        String decision = rs.getString("final_decision");
        var closedAt = rs.getTimestamp("closed_at");
        return new ReviewCase(rs.getLong("id"), rs.getString("transaction_id"), ReviewCase.Status.valueOf(rs.getString("status")),
            rs.getString("assigned_analyst"), decision == null ? null : ReviewCase.FinalDecision.valueOf(decision),
            rs.getString("comment"), rs.getTimestamp("opened_at").toInstant(), closedAt == null ? null : closedAt.toInstant());
    }
}
