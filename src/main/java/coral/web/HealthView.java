package coral.web;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import coral.detection.HealthObservations.Observation;

/**
 * The target's health as the operator should read it, from the recorded checks and the server's own clock:
 * <ul>
 *   <li><b>healthy</b> or <b>failing</b>: the latest check passed or failed and is recent;</li>
 *   <li><b>stale</b>: no check result for 3 health-check intervals, so the last result is no longer trustworthy;</li>
 *   <li><b>none</b>: no check has been recorded yet.</li>
 * </ul>
 * {@code observedAt} is when the server read the records, so ages never depend on the browser's clock.
 */
public record HealthView(String state, String label, String tone, String icon, Instant observedAt, Instant checkedAt,
                         Boolean ok, String detail, long ageSeconds, int failedInARow, List<Boolean> recent,
                         int recentOk) {

    static final int STALE_AFTER_INTERVALS = 3;

    public static HealthView of(List<Observation> newestFirst, Instant now, Duration interval) {
        List<Boolean> recent = new ArrayList<>();
        for (int i = newestFirst.size() - 1; i >= 0; i--) {
            recent.add(newestFirst.get(i).ok());
        }
        int recentOk = (int) recent.stream().filter(Boolean::booleanValue).count();
        if (newestFirst.isEmpty()) {
            return new HealthView("none", "Awaiting first check", "neutral", "clock", now, null, null, null, 0, 0, recent, 0);
        }
        Observation last = newestFirst.getFirst();
        long age = Math.max(0, Duration.between(last.checkedAt(), now).toSeconds());
        int failedInARow = 0;
        for (Observation o : newestFirst) {
            if (o.ok()) break;
            failedInARow++;
        }
        if (age > interval.toSeconds() * STALE_AFTER_INTERVALS) {
            return new HealthView("stale", "No recent check", "warning", "clock", now, last.checkedAt(), last.ok(), last.detail(),
                    age, failedInARow, recent, recentOk);
        }
        return last.ok()
                ? new HealthView("healthy", "Healthy", "success", "check-circle", now, last.checkedAt(), true, last.detail(), age,
                        0, recent, recentOk)
                : new HealthView("failing", "Not healthy", "danger", "x-circle", now, last.checkedAt(), false, last.detail(), age,
                        failedInARow, recent, recentOk);
    }
}
