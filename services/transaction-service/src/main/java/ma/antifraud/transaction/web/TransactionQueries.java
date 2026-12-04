package ma.antifraud.transaction.web;

import java.math.BigDecimal;
import java.time.Instant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import ma.antifraud.transaction.evaluation.DecisionResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;

@Service
public class TransactionQueries {
    public enum Status { RECEIVED, EVALUATED, PENDING_REVIEW, FINALIZED }
    public record ReviewOutcome(long caseId, String finalDecision, Instant reviewedAt) {}
    public record TransactionView(String transactionId, String customerId, BigDecimal amount, String currency,
            Instant timestamp, Status status, Instant receivedAt, DecisionResponse assessment, ReviewOutcome review) {}
    public record TransactionPage(List<TransactionView> content, int page, int size, long totalElements, long totalPages) {}
    private static final String SELECT = """
        SELECT t.*, k.response_json::text AS assessment, r.case_id, r.final_decision, r.reviewed_at
        FROM transactions t JOIN idempotency_keys k USING (transaction_id)
        LEFT JOIN transaction_reviews r USING (transaction_id)
        """;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final int limit;
    public TransactionQueries(JdbcTemplate jdbc, JsonMapper json, @Value("${transaction.max-page-size:100}") int limit) {
        if (limit < 1) throw new IllegalArgumentException("Positive page limit required");
        this.jdbc = jdbc; this.json = json; this.limit = limit;
    }
    @Transactional(readOnly=true)
    public TransactionView get(String id) {
        return jdbc.query(SELECT + " WHERE t.transaction_id = ?", (rs, row) -> view(rs), id).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ, timeout=5)
    public TransactionPage list(Status status, String customerId, int page, int size) {
        if (page < 0 || size < 1 || size > limit) throw new IllegalArgumentException("Invalid pagination");
        if (customerId != null && !customerId.matches("C-[0-9]{1,10}")) throw new IllegalArgumentException("Invalid customer ID");
        String state = status == null ? null : status.name();
        String where = " WHERE (?::varchar IS NULL OR t.status = ?) AND (?::varchar IS NULL OR t.customer_id = ?)";
        long count = jdbc.queryForObject("SELECT count(*) FROM transactions t" + where, Long.class, state, state, customerId, customerId);
        var rows = jdbc.query(SELECT + where + " ORDER BY t.received_at DESC, t.id DESC LIMIT ? OFFSET ?",
            (rs, row) -> view(rs), state, state, customerId, customerId, size, (long) page * size);
        return new TransactionPage(rows, page, size, count, count / size + (count % size == 0 ? 0 : 1));
    }
    private TransactionView view(ResultSet rs) throws SQLException {
        String response = rs.getString("assessment");
        return new TransactionView(rs.getString("transaction_id"), rs.getString("customer_id"), rs.getBigDecimal("amount"),
            rs.getString("currency"), rs.getTimestamp("occurred_at").toInstant(), Status.valueOf(rs.getString("status")),
            rs.getTimestamp("received_at").toInstant(), response == null ? null : json.readValue(response, DecisionResponse.class),
            rs.getObject("case_id") == null ? null : new ReviewOutcome(rs.getLong("case_id"), rs.getString("final_decision"),
                rs.getTimestamp("reviewed_at").toInstant()));
    }
}
