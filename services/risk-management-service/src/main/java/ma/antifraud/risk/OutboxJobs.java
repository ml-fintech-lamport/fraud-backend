package ma.antifraud.risk;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import ma.antifraud.outbox.OutboxRelay;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

final class OutboxJobs {
    private static final Logger log = LoggerFactory.getLogger(OutboxJobs.class);
    private final OutboxRelay relay;
    private final int retentionDays;

    OutboxJobs(OutboxRelay relay, int retentionDays) {
        if (retentionDays < 0) throw new IllegalArgumentException("Retention days must be nonnegative");
        this.relay = relay;
        this.retentionDays = retentionDays;
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval}")
    void publish() {
        try {
            relay.relayBatch();
        } catch (RuntimeException ex) {
            log.warn("Outbox poll failed; pending events will be retried ({})", ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${outbox.cleanup-interval}")
    void cleanup() {
        if (retentionDays == 0) return; // No deletion until a retention policy is explicitly configured.
        try {
            relay.purgePublishedBefore(Instant.now().minus(retentionDays, ChronoUnit.DAYS));
        } catch (RuntimeException ex) {
            log.warn("Outbox cleanup failed ({})", ex.getClass().getSimpleName());
        }
    }
}
