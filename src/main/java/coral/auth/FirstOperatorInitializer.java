package coral.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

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
    private final Environment env;

    public FirstOperatorInitializer(OperatorRepository operators, OperatorService service, Environment env) {
        this.operators = operators;
        this.service = service;
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) {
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
