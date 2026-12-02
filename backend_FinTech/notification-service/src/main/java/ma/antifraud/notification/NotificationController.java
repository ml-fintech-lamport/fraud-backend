package ma.antifraud.notification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import ma.antifraud.consumers.ResultPage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    record Entry(long id, UUID eventId, String type, String transactionId, Long caseId, String message,
            String status, boolean read, Instant createdAt, Instant sentAt) {}
    private final JdbcTemplate db;
    private final int maxSize;
    private static final RowMapper<Entry> ENTRY = (rs, n) -> {
        var sent = rs.getTimestamp("sent_at");
        return new Entry(rs.getLong("id"), rs.getObject("event_id", UUID.class), rs.getString("type"),
            rs.getString("transaction_id"), rs.getObject("case_id", Long.class), rs.getString("message"),
            rs.getString("status"), rs.getBoolean("is_read"), rs.getTimestamp("created_at").toInstant(),
            sent == null ? null : sent.toInstant());
    };
    public NotificationController(JdbcTemplate db, @Value("${PAGE_MAX_SIZE:100}") int maxSize) {
        this.db = db; this.maxSize = maxSize;
    }

    @GetMapping
    public ResultPage<Entry> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Boolean unread, @RequestParam(required = false) NotificationService.Type type) {
        ResultPage.validate(page, size, maxSize);
        String where = " FROM notifications WHERE true";
        var args = new ArrayList<Object>();
        if (unread != null) { where += " AND is_read = ?"; args.add(!unread); }
        if (type != null) { where += " AND type = ?"; args.add(type.name()); }
        long count = db.queryForObject("SELECT count(*)" + where, Long.class, args.toArray());
        args.add(size); args.add((long) page * size);
        return new ResultPage<>(db.query("SELECT *" + where + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
            ENTRY, args.toArray()), page, size, count);
    }

    @GetMapping("/unread-count")
    public Map<String, Long> unreadCount() {
        return Map.of("count", db.queryForObject("SELECT count(*) FROM notifications WHERE NOT is_read", Long.class));
    }

    @PatchMapping("/{id}/read")
    public Entry markRead(@PathVariable long id) {
        return db.query("UPDATE notifications SET is_read=true, read_at=COALESCE(read_at,now()) WHERE id=? RETURNING *",
            ENTRY, id).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
}
