package ma.antifraud.notification;

import java.util.UUID;
import ma.antifraud.consumers.EventDelivery;
import ma.antifraud.consumers.EventEnvelope;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.ImmediateRequeueAmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class NotificationService {
    enum Type { BLOCK, REVIEW, SYSTEM }
    enum Outcome { DONE, RETRY, EXHAUSTED }
    record Draft(UUID event, Type type, String transaction, Long caseId, String message) {}
    private final EventDelivery delivery;
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final JavaMailSender sender;
    private final boolean email;
    private final int maxAttempts, retention;
    private final String from, to;

    public NotificationService(EventDelivery delivery, JdbcTemplate db, TransactionTemplate transaction,
            ObjectProvider<JavaMailSender> mail, @Value("${NOTIFICATIONS_EMAIL_ENABLED:false}") boolean email,
            @Value("${SEND_MAX_ATTEMPTS:3}") int maxAttempts, @Value("${RETENTION_DAYS:30}") int retention,
            @Value("${MAIL_FROM:antifraud@localhost}") String from, @Value("${MAIL_TO:analysts@localhost}") String to) {
        this.delivery = delivery; this.db = db; this.transaction = transaction;
        this.email = email; this.maxAttempts = maxAttempts; this.retention = retention; this.from = from; this.to = to;
        this.sender = email ? mail.getObject() : null;
        if (maxAttempts < 1 || retention < 1) throw new IllegalArgumentException("Invalid send attempts or retention");
    }

    @RabbitListener(queues = "notification.q", ackMode = "AUTO")
    public void receive(Message message) {
        delivery.receive(message, e -> {
            var id = e.transactionId();
            var reason = e.choice("reason", "HIGH_PROBABILITY", "HIGH_UNCERTAINTY", "FALLBACK");
            var draft = switch (e.type()) {
                case "transaction.blocked" -> new Draft(e.id(), Type.BLOCK, id, null, "Transaction " + id + " blocked (" + reason + ")");
                case "transaction.review" -> new Draft(e.id(), Type.REVIEW, id, e.positive("case_id"), "Transaction " + id + " needs review (" + reason + ")");
                default -> throw EventEnvelope.invalid();
            };
            switch (deliver(draft)) {
                case DONE -> { }
                case RETRY -> {
                    // Avoid exhausting the bounded SMTP attempts immediately on a transient outage.
                    try { Thread.sleep(1000); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                    throw new ImmediateRequeueAmqpException("Notification delivery pending");
                }
                case EXHAUSTED -> throw new AmqpRejectAndDontRequeueException("Email attempts exhausted");
            }
        });
    }

    Outcome deliver(Draft d) {
        // Commit the dashboard entry before attempting an external channel.
        transaction.executeWithoutResult(status -> {
            if (db.update("INSERT INTO notification_receipts(event_id) VALUES (?) ON CONFLICT DO NOTHING", d.event()) == 1) {
                db.update("""
                    INSERT INTO notifications(event_id,type,transaction_id,case_id,message) VALUES (?,?,?,?,?)
                    """, d.event(), d.type().name(), d.transaction(), d.caseId(), d.message());
            }
        });
        return transaction.execute(status -> {
            var rows = db.queryForList("SELECT type, message, status, attempts FROM notifications WHERE event_id=? FOR UPDATE", d.event());
            if (rows.isEmpty() || "SENT".equals(rows.getFirst().get("status"))) return Outcome.DONE;
            int attempts = (int) rows.getFirst().get("attempts");
            if (attempts >= maxAttempts) return Outcome.EXHAUSTED;
            if (email) {
                var mail = new SimpleMailMessage();
                mail.setFrom(from); mail.setTo(to); mail.setSubject("Antifraud " + rows.getFirst().get("type")); mail.setText((String) rows.getFirst().get("message"));
                try { sender.send(mail); }
                catch (MailException ex) {
                    db.update("UPDATE notifications SET status='FAILED', attempts=attempts+1 WHERE event_id=?", d.event());
                    return attempts + 1 >= maxAttempts ? Outcome.EXHAUSTED : Outcome.RETRY;
                }
            }
            db.update("UPDATE notifications SET status='SENT', sent_at=clock_timestamp(), attempts=attempts+1 WHERE event_id=?", d.event());
            return Outcome.DONE;
        });
    }

    @Scheduled(fixedDelayString = "${NOTIFICATION_PURGE_INTERVAL_MS:3600000}")
    public void purgeRead() {
        db.update("DELETE FROM notifications WHERE is_read AND read_at < now() - (? * interval '1 day')", retention);
    }
}
