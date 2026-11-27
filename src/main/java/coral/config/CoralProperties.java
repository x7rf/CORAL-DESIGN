package coral.config;

import java.time.Duration;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;

/**
 * The four FR-29 settings, read from config/coral.yml.
 * Durations accept a unit (10s, 5m); a bare number means seconds.
 * Every value is checked when CORAL starts, so a bad setting stops startup with a clear message.
 */
@ConfigurationProperties("coral")
public record CoralProperties(
        @DurationUnit(ChronoUnit.SECONDS) Duration healthCheckInterval,
        Integer attemptLimit,
        @DurationUnit(ChronoUnit.SECONDS) Duration stageTimeLimit,
        @DurationUnit(ChronoUnit.SECONDS) Duration observationPeriod,
        ZoneId displayTimeZone) {

    public CoralProperties {
        require(healthCheckInterval, "coral.health-check-interval");
        require(attemptLimit, "coral.attempt-limit");
        require(stageTimeLimit, "coral.stage-time-limit");
        require(observationPeriod, "coral.observation-period");
        between("coral.health-check-interval", healthCheckInterval, Duration.ofSeconds(1), Duration.ofMinutes(10));
        if (attemptLimit < 1 || attemptLimit > 10) {
            throw new IllegalArgumentException("coral.attempt-limit must be between 1 and 10 (was " + attemptLimit + ")");
        }
        between("coral.stage-time-limit", stageTimeLimit, Duration.ofSeconds(10), Duration.ofHours(1));
        between("coral.observation-period", observationPeriod, healthCheckInterval, Duration.ofHours(1));
        if (displayTimeZone == null) {
            displayTimeZone = ZoneId.of("UTC");
        }
    }

    private static void require(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is missing: set it in config/coral.yml");
        }
    }

    private static void between(String name, Duration value, Duration min, Duration max) {
        if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw new IllegalArgumentException(name + " must be between " + human(min) + " and " + human(max)
                    + " (was " + human(value) + ")");
        }
    }

    public static String human(Duration d) {
        if (d.isZero()) return "0s";
        if (d.toSeconds() % 3600 == 0) return d.toHours() + "h";
        if (d.toSeconds() % 60 == 0) return d.toMinutes() + "m";
        if (d.toMillis() % 1000 == 0) return d.toSeconds() + "s";
        return d.toMillis() + "ms";
    }
}
