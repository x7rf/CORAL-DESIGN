package bank.admin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Demo-only switch for CORAL's scenario S6: while the configured file exists, /health answers 503 DOWN. It is off unless
 * BANK_DEMO_HEALTH_SWITCH names a file, and a restart clears it (the file is removed at startup), so a rollback, which
 * restarts the bank, brings health back.
 */
@Component
class DemoHealthSwitch {
    private static final Logger log = LoggerFactory.getLogger(DemoHealthSwitch.class);
    private final Path file;

    DemoHealthSwitch(@Value("${bank.demo-health-switch:}") String file) {
        this.file = file.isBlank() ? null : Path.of(file);
        if (this.file != null) {
            try {
                Files.deleteIfExists(this.file);
            } catch (IOException e) {
                log.warn("Could not clear the demo health switch {}: {}", this.file, e.getMessage());
            }
        }
    }

    boolean on() {
        return file != null && Files.exists(file);
    }
}
