package ma.antifraud.notification;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
public class AlertWebhook {
    private final NotificationService notifications;
    public AlertWebhook(NotificationService notifications) { this.notifications = notifications; }

    @PostMapping("/internal/alerts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void receive(@RequestBody JsonNode body) {
        var list = body.path("alerts");
        if (!list.isArray() || list.size() > 1000) throw new IllegalArgumentException();
        var drafts = new ArrayList<NotificationService.Draft>();
        for (var alert : list) {
            String status = alert.path("status").asString("");
            if (status.equals("resolved")) continue;
            String fingerprint = alert.path("fingerprint").asString("");
            if (!status.equals("firing") || !fingerprint.matches("[a-zA-Z0-9_-]{1,128}")) throw new IllegalArgumentException();
            Instant start;
            try { start = Instant.parse(alert.path("startsAt").asString("")); }
            catch (java.time.DateTimeException ex) { throw new IllegalArgumentException(); }
            var id = UUID.nameUUIDFromBytes(("alertmanager/" + fingerprint + "/" + start).getBytes(StandardCharsets.UTF_8));
            String name = alert.path("labels").path("alertname").asString("System alert");
            String summary = alert.path("annotations").path("summary").asString(name);
            String message = summary.replaceAll("\\p{Cntrl}", " ").strip()
                .replaceAll("(?<![^\\s@])[^\\s@]++@[^\\s@]++", "[redacted]");
            if (message.isBlank()) message = "System alert";
            int length = message.codePointCount(0, message.length());
            if (length > 500) message = message.substring(0, message.offsetByCodePoints(0, 500));
            drafts.add(new NotificationService.Draft(id, NotificationService.Type.SYSTEM, null, null, message));
        }
        boolean retry = false;
        for (var draft : drafts) {
            if (notifications.deliver(draft) == NotificationService.Outcome.RETRY) retry = true;
        }
        if (retry) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
