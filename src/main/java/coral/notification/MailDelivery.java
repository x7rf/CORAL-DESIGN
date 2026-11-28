package coral.notification;

import java.time.Clock;
import java.util.HexFormat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

import coral.notification.Notifications.Notification;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

/**
 * Sends pending alert emails over SMTP (Mailpit in Compose) and records each result. A sent email is marked SENT and
 * never sent again, whether the request is repeated or CORAL restarts; a failed send is retried a few times, then
 * marked FAILED. Each message carries a Message-ID derived from the status change and recipient, so a mail client
 * can also recognise a repeat.
 */
@Component
public class MailDelivery {

    private static final Logger log = LoggerFactory.getLogger(MailDelivery.class);
    private static final int BATCH = 20;

    /** Sends one message; tests replace it. */
    public interface Sender {
        boolean configured();

        void send(Notification notification, String from) throws Exception;
    }

    private final Notifications notifications;
    private final Sender sender;
    private final AlertService.Settings settings;
    private final Clock clock;
    private boolean warned;

    public MailDelivery(Notifications notifications, Sender sender, AlertService.Settings settings, Clock clock) {
        this.notifications = notifications;
        this.sender = sender;
        this.settings = settings;
        this.clock = clock;
    }

    /** Called on a fixed delay. Returns how many emails were sent. Never throws. */
    public synchronized int deliverPending() {
        if (!sender.configured()) {
            if (!warned && !notifications.pending(1).isEmpty()) {
                log.warn("Alert emails are waiting, but no mail server is configured (spring.mail.host)");
                warned = true;
            }
            return 0;
        }
        int sent = 0;
        try {
            for (Notification n : notifications.pending(BATCH)) {
                try {
                    sender.send(n, settings.from());
                    if (notifications.markSent(n.id(), clock.instant())) {
                        sent++;
                        log.info("Alert for cycle #{} sent to {}: {}", n.cycleId(), n.recipient(), n.subject());
                    }
                } catch (Exception e) {
                    log.warn("Alert for cycle #{} to {} not sent: {}", n.cycleId(), n.recipient(), e.getMessage());
                    notifications.markAttemptFailed(n.id(), String.valueOf(e.getMessage()), settings.maxAttempts());
                }
            }
        } catch (RuntimeException e) {
            log.error("Alert delivery failed", e);
        }
        return sent;
    }

    /** The real sender: Spring's JavaMailSender, present when spring.mail.host is set. */
    @Component
    static class SmtpSender implements Sender {

        private final ObjectProvider<JavaMailSender> mail;

        SmtpSender(ObjectProvider<JavaMailSender> mail) {
            this.mail = mail;
        }

        @Override
        public boolean configured() {
            return mail.getIfAvailable() != null;
        }

        @Override
        public void send(Notification n, String from) throws MessagingException, MailException {
            JavaMailSender sender = mail.getObject();
            MimeMessage message = new MimeMessage(sender.createMimeMessage().getSession()) {
                @Override
                protected void updateMessageID() throws MessagingException {
                    setHeader("Message-ID", messageId(n));
                }
            };
            message.setFrom(from);
            message.setRecipients(MimeMessage.RecipientType.TO, n.recipient());
            message.setSubject(n.subject(), "UTF-8");
            message.setText(n.body(), "UTF-8");
            message.setHeader("X-CORAL-Cycle", String.valueOf(n.cycleId()));
            sender.send(message);
        }
    }

    static String messageId(Notification n) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(n.recipient().toLowerCase().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "<coral-cycle-" + n.cycleId() + "-change-" + n.statusChangeId() + "-"
                    + HexFormat.of().formatHex(hash).substring(0, 12) + "@coral.local>";
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
