package coral.detection;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.temporal.ChronoUnit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;

/**
 * Where the watched application (the Banking System) is, from the coral.target section of config/coral.yml.
 * The health checks run every coral.health-check-interval (FR-02); the log file is read every log-poll-interval.
 *
 * @param enabled         false turns off health checks and log collection (the tests do this)
 * @param healthUrl       the target's health endpoint; HTTP 200 with status UP counts as OK (D-08)
 * @param healthTimeout   no complete reply within this time counts as a failed check (D-08: 2 s)
 * @param logFile         the target's JSON log file, one entry per line
 * @param logPollInterval how often new log lines are read; at most one health-check interval (NFR-02)
 * @param catalogue       the read-only catalogue of known problem types (FR-03)
 * @param appPackage      package prefix of the target's own classes, used to name a cycle after its top frame
 * @param replay          true re-reads the log from the start once at startup; stored occurrences are skipped
 */
@ConfigurationProperties("coral.target")
public record TargetProperties(
        Boolean enabled,
        URI healthUrl,
        @DurationUnit(ChronoUnit.SECONDS) Duration healthTimeout,
        Path logFile,
        @DurationUnit(ChronoUnit.SECONDS) Duration logPollInterval,
        Path catalogue,
        String appPackage,
        Boolean replay) {

    public TargetProperties {
        enabled = enabled == null || enabled;
        healthUrl = healthUrl == null ? URI.create("http://localhost:8000/health") : healthUrl;
        healthTimeout = healthTimeout == null ? Duration.ofSeconds(2) : healthTimeout;
        logFile = logFile == null ? Path.of("bank-logs", "bank.log") : logFile;
        logPollInterval = logPollInterval == null ? Duration.ofSeconds(1) : logPollInterval;
        catalogue = catalogue == null ? Path.of("catalogue", "problem-types.yml") : catalogue;
        appPackage = appPackage == null || appPackage.isBlank() ? "bank." : appPackage;
        replay = replay != null && replay;
        if (!"http".equals(healthUrl.getScheme()) && !"https".equals(healthUrl.getScheme())) {
            throw new IllegalArgumentException("coral.target.health-url must be an http or https URL (was " + healthUrl + ")");
        }
        between("coral.target.health-timeout", healthTimeout, Duration.ofMillis(100), Duration.ofSeconds(30));
        between("coral.target.log-poll-interval", logPollInterval, Duration.ofMillis(100), Duration.ofMinutes(10));
    }

    private static void between(String name, Duration value, Duration min, Duration max) {
        if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException(name + " must be between " + min.toMillis() + "ms and "
                    + max.toMillis() + "ms (was " + value.toMillis() + "ms)");
        }
    }
}
