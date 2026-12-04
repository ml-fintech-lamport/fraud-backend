package ma.antifraud.audit;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import ma.antifraud.consumers.ResultPage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {
    record Entry(long id, UUID eventId, Instant occurredAt, Instant recordedAt, String actorType, String actor,
        String action, String transactionId, JsonNode details) {}
    private final JdbcTemplate db;
    private final RowMapper<Entry> entry;
    private final int maxSize;
    public AuditController(JdbcTemplate db, JsonMapper json, @Value("${PAGE_MAX_SIZE:100}") int maxSize) {
        this.db = db; this.maxSize = maxSize;
        entry = (rs, i) -> new Entry(rs.getLong("id"), rs.getObject("event_id", UUID.class),
            rs.getTimestamp("occurred_at").toInstant(), rs.getTimestamp("recorded_at").toInstant(),
            rs.getString("actor_type"), rs.getString("actor"), rs.getString("action"), rs.getString("transaction_id"),
            json.readTree(rs.getString("details_json")));
    }
    @GetMapping
    public ResultPage<Entry> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) AuditEvents.Action action, @RequestParam(required = false) String transactionId,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to) {
        ResultPage.validate(page, size, maxSize);
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("Invalid interval");
        String where = " FROM audit_log WHERE true";
        var params = new ArrayList<Object>();
        if (action != null) { where += " AND action = ?"; params.add(action.name()); }
        if (transactionId != null) { where += " AND transaction_id = ?"; params.add(transactionId); }
        if (from != null) { where += " AND occurred_at >= ?"; params.add(Timestamp.from(from)); }
        if (to != null) { where += " AND occurred_at <= ?"; params.add(Timestamp.from(to)); }
        long count = db.queryForObject("SELECT count(*)" + where, Long.class, params.toArray());
        params.add(size); params.add((long) page * size);
        var rows = db.query("SELECT *" + where + " ORDER BY occurred_at DESC, id DESC LIMIT ? OFFSET ?", entry, params.toArray());
        return new ResultPage<>(rows, page, size, count);
    }
    @GetMapping("/transactions/{transactionId}")
    public List<Entry> history(@PathVariable String transactionId) {
        var rows = db.query("SELECT * FROM audit_log WHERE transaction_id = ? ORDER BY occurred_at, id", entry, transactionId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows;
    }
}
