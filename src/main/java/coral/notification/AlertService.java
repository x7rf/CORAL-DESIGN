package coral.notification;

import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Service;

import coral.deployment.DeploymentEvents;
import coral.deployment.DeploymentEvents.DeploymentEvent;
import coral.deployment.DeploymentEvents.Kind;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.RepairCycle;

/**
 * FR-26 and D-16: every operator with an email address gets one email when a cycle enters Awaiting Approval,
 * Unresolved or Rolled Back. The emails are written to the notification table in the same transaction as the status
 * change, so they exist exactly when the change does; {@link MailDelivery} sends them and records the result.
 */
@Service
public class AlertService {

    /** Alert settings from coral.notifications in config/coral.yml. */
    @ConfigurationProperties("coral.notifications")
    public record Settings(String baseUrl, String from, Integer maxAttempts) {

        public Settings {
            baseUrl = baseUrl == null || baseUrl.isBlank() ? "http://localhost:8080" : baseUrl.replaceAll("/+$", "");
            from = from == null || from.isBlank() ? "coral@localhost" : from;
            maxAttempts = maxAttempts == null ? 5 : maxAttempts;
        }
    }

    static final EnumSet<CycleStatus> ALERTING = EnumSet.of(CycleStatus.AWAITING_APPROVAL, CycleStatus.UNRESOLVED,
            CycleStatus.ROLLED_BACK);
    public static final String ROLLBACK_NOT_VERIFIED = "ACTION NEEDED: rollback not verified";
    public static final String APPROVED_PATCH_INVALID = "approved patch no longer valid on the current release";

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    private final Notifications notifications;
    private final OperatorEmails emails;
    private final DeploymentEvents deployments;
    private final Settings settings;
    private final Clock clock;

    public AlertService(Notifications notifications, OperatorEmails emails, DeploymentEvents deployments,
                        Settings settings, Clock clock) {
        this.notifications = notifications;
        this.emails = emails;
        this.deployments = deployments;
        this.settings = settings;
        this.clock = clock;
    }

    /** Called by LifecycleService inside the transaction that records a status change. */
    public void statusChanged(RepairCycle cycle, long statusChangeId, CycleStatus to, String note) {
        if (!ALERTING.contains(to)) {
            return;
        }
        List<OperatorEmails.Address> recipients = emails.all();
        if (recipients.isEmpty()) {
            log.warn("Cycle #{} is {} but no operator has an email address (set CORAL_FIRST_OPERATOR_EMAIL in .env)",
                    cycle.id(), to);
            return;
        }
        String subject = subject(cycle, to, note);
        String body = body(cycle, to, note);
        for (OperatorEmails.Address recipient : recipients) {
            notifications.create(cycle.id(), statusChangeId, recipient.email(), subject, body, clock.instant());
        }
    }

    String subject(RepairCycle cycle, CycleStatus to, String note) {
        return switch (to) {
            case AWAITING_APPROVAL -> "CORAL cycle #" + cycle.id() + " is awaiting approval";
            case ROLLED_BACK -> rollbackUnverified(cycle.id()).isPresent()
                    ? ROLLBACK_NOT_VERIFIED + ": CORAL cycle #" + cycle.id()
                    : "CORAL cycle #" + cycle.id() + " was rolled back";
            default -> note != null && note.contains(APPROVED_PATCH_INVALID)
                    ? "CORAL cycle #" + cycle.id() + " is unresolved: " + APPROVED_PATCH_INVALID
                    : "CORAL cycle #" + cycle.id() + " is unresolved";
        };
    }

    String body(RepairCycle cycle, CycleStatus to, String note) {
        StringBuilder text = new StringBuilder();
        text.append("Cycle #").append(cycle.id()).append(": ").append(cycle.title()).append('\n');
        text.append("New status: ").append(label(to)).append('\n');
        text.append("Problem type: ").append(cycle.problemType()).append('\n');
        if (cycle.riskLevel() != null) {
            text.append("Risk: ").append(cycle.riskLevel()).append('\n');
        }
        text.append("Reason: ").append(note == null || note.isBlank() ? "(none recorded)" : note).append('\n');
        rollbackUnverified(cycle.id()).ifPresent(e -> text.append('\n').append(ROLLBACK_NOT_VERIFIED)
                .append(". Automatic deployment is paused until an operator checks the bank and resumes it.\n")
                .append("Why: ").append(e.detail()).append('\n'));
        if (to == CycleStatus.AWAITING_APPROVAL) {
            text.append("\nReview the risk reason, the diff and the test results, then approve or reject. Approving queues the patch"
                    + " for automatic deployment; while deployment is paused it waits in the queue.\n");
        }
        text.append("\nHistory: ").append(settings.baseUrl()).append("/cycles/").append(cycle.id()).append('\n');
        text.append("\nThis message was sent by CORAL to every operator.\n");
        return text.toString();
    }

    private Optional<DeploymentEvent> rollbackUnverified(long cycleId) {
        List<DeploymentEvent> events = deployments.forCycle(cycleId);
        return events.isEmpty() || events.getLast().kind() != Kind.ROLLBACK_UNVERIFIED
                ? Optional.empty() : Optional.of(events.getLast());
    }

    private static String label(CycleStatus status) {
        return switch (status) {
            case AWAITING_APPROVAL -> "Awaiting Approval";
            case ROLLED_BACK -> "Rolled Back";
            default -> status.name().charAt(0) + status.name().substring(1).toLowerCase();
        };
    }
}
