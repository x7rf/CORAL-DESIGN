package coral.auth;

import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import coral.notification.OperatorEmails;

/**
 * Creates the first operator from locally supplied credentials, but only while no operator exists.
 * Set CORAL_FIRST_OPERATOR_USERNAME and CORAL_FIRST_OPERATOR_PASSWORD in a local .env file (never committed).
 * Once an operator exists these values are ignored, so they can be removed after the first sign-in.
 */
@Component
public class FirstOperatorInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FirstOperatorInitializer.class);

    private final OperatorRepository operators;
    private final OperatorService service;
    private final OperatorEmails emails;
    private final Environment env;
    private final Clock clock;

    public FirstOperatorInitializer(OperatorRepository operators, OperatorService service, OperatorEmails emails,
                                    Environment env, Clock clock) {
        this.operators = operators;
        this.service = service;
        this.emails = emails;
        this.env = env;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        createFirstOperator();
        saveFirstOperatorEmail();
    }

    /**
     * D-16: alerts go to every operator's email address. CORAL_FIRST_OPERATOR_EMAIL sets the first operator's
     * address at every start, so it can be added or changed later; an empty value leaves it as it was.
     */
    private void saveFirstOperatorEmail() {
        String username = env.getProperty("CORAL_FIRST_OPERATOR_USERNAME", "").trim().toLowerCase();
        String email = env.getProperty("CORAL_FIRST_OPERATOR_EMAIL", "").trim();
        if (username.isEmpty() || email.isEmpty() || !operators.exists(username)) {
            return;
        }
        if (!OperatorEmails.valid(email)) {
            log.warn("CORAL_FIRST_OPERATOR_EMAIL is not an email address; alerts for '{}' are not sent", username);
            return;
        }
        emails.set(username, email, clock.instant());
        log.info("Alerts for operator '{}' go to {}", username, email);
    }

    private void createFirstOperator() {
        if (operators.count() > 0) {
            return;
        }
        String username = env.getProperty("CORAL_FIRST_OPERATOR_USERNAME", "").trim();
        String password = env.getProperty("CORAL_FIRST_OPERATOR_PASSWORD", "");
        if (username.isEmpty() || password.isEmpty()) {
            log.warn("No operators exist yet. Set CORAL_FIRST_OPERATOR_USERNAME and CORAL_FIRST_OPERATOR_PASSWORD "
                    + "in your local .env file and restart CORAL (see README, 'First sign-in').");
            return;
        }
        service.create(username, password, "system");
        log.info("Created the first operator '{}'. You can now remove CORAL_FIRST_OPERATOR_PASSWORD from .env.",
                username.toLowerCase());
    }
}
