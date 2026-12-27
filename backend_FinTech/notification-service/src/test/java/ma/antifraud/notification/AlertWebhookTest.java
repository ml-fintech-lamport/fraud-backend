package ma.antifraud.notification;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Unit tests of the Alertmanager webhook parsing. No database, no Docker. */
class AlertWebhookTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private NotificationService service;
    private AlertWebhook webhook;

    @BeforeEach
    void setUp() {
        service = mock(NotificationService.class);
        when(service.deliver(any())).thenReturn(NotificationService.Outcome.DONE);
        webhook = new AlertWebhook(service);
    }

    private static String alert(String status, String fingerprint, String startsAt, String annotations) {
        return """
            {"status":"%s","fingerprint":"%s","startsAt":"%s","labels":{"alertname":"DiskFull"},"annotations":%s}"""
            .formatted(status, fingerprint, startsAt, annotations);
    }

    private void send(String... alerts) {
        webhook.receive(json.readTree("{\"alerts\":[" + String.join(",", alerts) + "]}"));
    }

    private NotificationService.Draft delivered() {
        var draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(service).deliver(draft.capture());
        return draft.getValue();
    }

    @Test
    void firingAlertBecomesASystemNotification() {
        send(alert("firing", "abc123", "2026-12-01T10:00:00Z", "{\"summary\":\"Disk almost full\"}"));
        var draft = delivered();
        assertEquals(NotificationService.Type.SYSTEM, draft.type());
        assertEquals("Disk almost full", draft.message());
        assertNull(draft.transaction());
        assertNull(draft.caseId());
    }

    @Test
    void sameAlertAlwaysGetsTheSameEventIdSoDuplicatesAreIgnored() {
        var a = alert("firing", "abc123", "2026-12-01T10:00:00Z", "{\"summary\":\"x\"}");
        send(a);
        send(a);
        var draft = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(service, times(2)).deliver(draft.capture());
        UUID first = draft.getAllValues().get(0).event();
        assertEquals(first, draft.getAllValues().get(1).event());
        send(alert("firing", "abc123", "2026-12-01T11:00:00Z", "{\"summary\":\"x\"}"));
        var all = ArgumentCaptor.forClass(NotificationService.Draft.class);
        verify(service, times(3)).deliver(all.capture());
        assertNotEquals(first, all.getAllValues().get(2).event(), "a new startsAt is a new alert");
    }

    @Test
    void emailsAreRedactedAndControlCharactersRemoved() {
        send(alert("firing", "f1", "2026-12-01T10:00:00Z", "{\"summary\":\"Contact ops@corp.com\\nnow\"}"));
        String message = delivered().message();
        assertFalse(message.contains("ops@corp.com"));
        assertTrue(message.contains("[redacted]"));
        assertFalse(message.contains("\n"));
    }

    @Test
    void messageFallsBackToTheAlertNameWhenThereIsNoSummary() {
        send(alert("firing", "f2", "2026-12-01T10:00:00Z", "{}"));
        assertEquals("DiskFull", delivered().message());
    }

    @Test
    void longMessagesAreCutAt500Characters() {
        send(alert("firing", "f3", "2026-12-01T10:00:00Z", "{\"summary\":\"" + "a".repeat(900) + "\"}"));
        assertEquals(500, delivered().message().length());
    }

    @Test
    void aVeryLongSummaryIsProcessedQuickly() {
        String summary = "a".repeat(100_000);
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () ->
            send(alert("firing", "f9", "2026-12-01T10:00:00Z", "{\"summary\":\"" + summary + "\"}")));
        assertEquals(500, delivered().message().length());
    }

    @Test
    void resolvedAlertsAreIgnored() {
        send(alert("resolved", "f4", "2026-12-01T10:00:00Z", "{\"summary\":\"back to normal\"}"));
        verify(service, never()).deliver(any());
    }

    @Test
    void invalidPayloadsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> webhook.receive(json.readTree("{\"alerts\":\"no\"}")));
        assertThrows(IllegalArgumentException.class, () -> webhook.receive(json.readTree("{}")));
        assertThrows(IllegalArgumentException.class,
            () -> send(alert("firing", "bad fingerprint!", "2026-12-01T10:00:00Z", "{}")));
        assertThrows(IllegalArgumentException.class, () -> send(alert("firing", "f5", "yesterday", "{}")));
        assertThrows(IllegalArgumentException.class, () -> send(alert("pending", "f6", "2026-12-01T10:00:00Z", "{}")));
        verify(service, never()).deliver(any());
    }

    @Test
    void moreThanAThousandAlertsAreRefused() {
        var one = alert("firing", "f7", "2026-12-01T10:00:00Z", "{}");
        assertThrows(IllegalArgumentException.class, () -> send(java.util.Collections.nCopies(1001, one).toArray(new String[0])));
    }

    @Test
    void aTemporaryDeliveryProblemAsksAlertmanagerToRetryLater() {
        when(service.deliver(any())).thenReturn(NotificationService.Outcome.RETRY);
        var ex = assertThrows(ResponseStatusException.class,
            () -> send(alert("firing", "f8", "2026-12-01T10:00:00Z", "{}")));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
    }
}
