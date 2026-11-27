package coral.web;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;

import org.springframework.stereotype.Component;

import coral.config.CoralProperties;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.RiskLevel;

/** How statuses, risk levels and times look on every page (docs/design.md §5). Used from templates as ${@display}. */
@Component("display")
public class Display {

    /** A chip always pairs its colour (tone) with an icon and a text label. */
    public record Chip(String label, String tone, String icon) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter TIME_MILLIS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.ENGLISH);

    private final CoralProperties properties;

    public Display(CoralProperties properties) {
        this.properties = properties;
    }

    public Chip status(CycleStatus status) {
        return switch (status) {
            case DETECTED -> new Chip("Detected", "info", "clock");
            case LOCALIZED -> new Chip("Localized", "info", "activity");
            case REPAIRING -> new Chip("Repairing", "info", "activity");
            case VALIDATING -> new Chip("Validating", "info", "activity");
            case AWAITING_APPROVAL -> new Chip("Awaiting approval", "warning", "alert-circle");
            case DEPLOYING -> new Chip("Deploying", "info", "activity");
            case OBSERVING -> new Chip("Observing", "info", "eye");
            case HEALED -> new Chip("Healed", "done", "check-circle");
            case UNRESOLVED -> new Chip("Unresolved", "danger", "x-circle");
            case ROLLED_BACK -> new Chip("Rolled back", "danger", "rollback");
        };
    }

    public Chip risk(RiskLevel risk) {
        return switch (risk) {
            case LOW -> new Chip("Low risk", "neutral", "meter");
            case MEDIUM -> new Chip("Medium risk", "warning", "meter");
            case HIGH -> new Chip("High risk", "danger", "meter");
        };
    }

    /** Number of filled bars in the risk meter, so the level reads without colour. */
    public int riskBars(RiskLevel risk) {
        return risk.ordinal() + 1;
    }

    public String label(CycleStatus status) {
        return status == null ? "Opened" : status(status).label();
    }

    public String time(Instant instant) {
        return instant == null ? "" : TIME.format(instant.atZone(properties.displayTimeZone()));
    }

    /** Log times keep milliseconds, so separate occurrences in the same second stay distinguishable. */
    public String timeMillis(Instant instant) {
        return instant == null ? "" : TIME_MILLIS.format(instant.atZone(properties.displayTimeZone()));
    }

    /** A short measured duration, such as "0.62 s". */
    public String seconds(Duration d) {
        return String.format(Locale.ENGLISH, "%.2f s", d.toMillis() / 1000.0);
    }

    public String dateTime(Instant instant) {
        return instant == null ? "" : DATE_TIME.format(instant.atZone(properties.displayTimeZone()));
    }

    public String iso(Instant instant) {
        return instant == null ? "" : instant.toString();
    }

    public String zone() {
        return properties.displayTimeZone().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }

    public String duration(Duration d) {
        if (d.toSeconds() % 3600 == 0) return d.toHours() + " h";
        if (d.toSeconds() % 60 == 0) return d.toMinutes() + " min";
        return d.toSeconds() + " s";
    }

    public String initials(String username) {
        if (username == null || username.isBlank()) return "?";
        String[] parts = username.split("[._-]");
        String first = parts[0].substring(0, 1);
        String second = parts.length > 1 && !parts[1].isEmpty() ? parts[1].substring(0, 1)
                : (parts[0].length() > 1 ? parts[0].substring(1, 2) : "");
        return (first + second).toUpperCase(Locale.ROOT);
    }
}
