package bank.admin;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public health endpoint for CORAL: 200 {"status":"UP"} when the database answers, otherwise 503 {"status":"DOWN"}.
 * The demo health switch (scenario S6) also makes it answer 503 DOWN.
 */
@RestController
class Health {
    private static final Logger log = LoggerFactory.getLogger(Health.class);
    private final JdbcClient db;
    private final DemoHealthSwitch demoSwitch;

    Health(JdbcClient db, DemoHealthSwitch demoSwitch) {
        this.db = db;
        this.demoSwitch = demoSwitch;
    }

    @GetMapping(value = "/health", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, String>> health() {
        if (demoSwitch.on()) {
            log.warn("Health check: the demo health switch is on");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN"));
        }
        try {
            db.sql("SELECT 1").query(Integer.class).single();
            return ResponseEntity.ok(Map.of("status", "UP"));
        } catch (DataAccessException e) {
            log.warn("Health check: the database is unavailable ({})", e.getMostSpecificCause().getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("status", "DOWN"));
        }
    }
}
