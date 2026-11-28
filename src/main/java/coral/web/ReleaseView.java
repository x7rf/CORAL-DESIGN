package coral.web;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import coral.config.CoralProperties;
import coral.deployment.BankRuntime;
import coral.deployment.DeploymentEvents;
import coral.deployment.DeploymentEvents.DeploymentEvent;
import coral.deployment.DeploymentEvents.Kind;
import coral.deployment.ObservationWindows;
import coral.deployment.Releases;
import coral.notification.Notifications;
import coral.repair.Patches;
import coral.repair.Patches.Patch;
import coral.sandbox.BaselineTests;
import coral.sandbox.ValidationRuns;
import coral.worker.WorkQueue;

/**
 * What the Cycle History page shows about a patch's review and release (FR-13 to FR-20, FR-25): the risk reason next
 * to the diff and the test results, the release's identity, the deployment and rollback records, the observation
 * period, the alert emails, and the queue position.
 */
@Component
public class ReleaseView {

    /** The review and release facts for one cycle. */
    public record CycleRelease(String riskReason, ValidationRuns.Run patchRun, List<String> expectedTests,
                               List<Releases.Release> releases, Releases.Release deployed, Releases.Release backup,
                               List<DeploymentEvent> events, DeploymentEvent unverified, ObservationWindows.Window window,
                               Instant observationEnds, List<Notifications.Notification> emails, Outcome observation,
                               Outcome rollback, List<ObservationWindows.Window> windows, String deployedLabel) {
    }

    /** One result line on the Release card: tone, a short label and the recorded detail. */
    public record Outcome(String tone, String icon, String label, String detail) {
    }

    /** The bank's /version as read just now, or null. */
    public record Running(String version, String jarSha256, Instant readAt) {
    }

    private final Patches patches;
    private final ValidationRuns runs;
    private final BaselineTests baselineTests;
    private final Releases releases;
    private final DeploymentEvents events;
    private final ObservationWindows windows;
    private final Notifications notifications;
    private final WorkQueue work;
    private final BankRuntime bank;
    private final CoralProperties properties;
    private final JdbcClient jdbc;
    private final java.time.Clock clock;

    public ReleaseView(Patches patches, ValidationRuns runs, BaselineTests baselineTests, Releases releases,
                       DeploymentEvents events, ObservationWindows windows, Notifications notifications, WorkQueue work,
                       BankRuntime bank, CoralProperties properties, JdbcClient jdbc, java.time.Clock clock) {
        this.patches = patches;
        this.runs = runs;
        this.baselineTests = baselineTests;
        this.releases = releases;
        this.events = events;
        this.windows = windows;
        this.notifications = notifications;
        this.work = work;
        this.bank = bank;
        this.properties = properties;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public CycleRelease forCycle(long cycleId) {
        Patch patch = patches.latestFor(cycleId).orElse(null);
        String riskReason = patch == null ? null : patches.eventsFor(patch.id()).stream()
                .filter(e -> e.kind().equals("ACCEPTED")).map(Patches.PatchEvent::detail).reduce((a, b) -> b).orElse(null);
        ValidationRuns.Run patchRun = patch == null ? null : runs.forPatch(patch.id()).orElse(null);
        List<DeploymentEvent> all = events.forCycle(cycleId);
        String deployedVersion = all.stream().filter(e -> e.kind() == Kind.DEPLOY_STARTED).map(DeploymentEvent::version)
                .reduce((a, b) -> b).orElse(null);
        List<Releases.Release> cycleReleases = releases.forCycle(cycleId);
        Releases.Release deployed = deployedVersion == null ? null : cycleReleases.stream()
                .filter(r -> r.origin() == Releases.Origin.VALIDATED && r.revision().equals(deployedVersion))
                .reduce((a, b) -> b).orElse(null);
        Releases.Release backup = releases.backupFor(cycleId).orElse(null);
        DeploymentEvent unverified = all.isEmpty() || all.getLast().kind() != Kind.ROLLBACK_UNVERIFIED ? null : all.getLast();
        List<ObservationWindows.Window> allWindows = windows.forCycle(cycleId);
        ObservationWindows.Window window = allWindows.isEmpty() ? null : allWindows.getLast();
        Instant ends = window == null ? null : window.startedAt().plus(properties.observationPeriod());
        return new CycleRelease(riskReason, patchRun, List.copyOf(baselineTests.expectedFor(cycleId)), cycleReleases,
                deployed, backup, all, unverified, window, ends, notifications.forCycle(cycleId),
                observation(all, window, ends), rollback(all), allWindows, deployedLabel(all));
    }

    /** "Deployed" only when the release answered on /version; a start that failed or is still running says so. */
    static String deployedLabel(List<DeploymentEvent> events) {
        DeploymentEvent started = last(events, Kind.DEPLOY_STARTED);
        if (started == null) {
            return null;
        }
        DeploymentEvent ok = last(events, Kind.DEPLOY_OK);
        DeploymentEvent failed = last(events, Kind.DEPLOY_FAILED);
        if (failed != null && !failed.occurredAt().isBefore(started.occurredAt())) {
            return "Deployment attempted (failed to start)";
        }
        return ok != null && !ok.occurredAt().isBefore(started.occurredAt()) ? "Deployed" : "Deploying";
    }

    /** How observation ended, or that it is still running (FR-19). Null when the release never answered healthy. */
    static Outcome observation(List<DeploymentEvent> events, ObservationWindows.Window window, Instant ends) {
        DeploymentEvent healed = last(events, Kind.HEALED);
        if (healed != null) {
            return new Outcome("success", "check-circle", "Healed", healed.detail() + " on " + healed.version());
        }
        DeploymentEvent ok = last(events, Kind.DEPLOY_OK);
        DeploymentEvent rollback = last(events, Kind.ROLLBACK_STARTED);
        if (ok != null && rollback != null && rollback.occurredAt().isAfter(ok.occurredAt())) {
            return new Outcome("danger", "x-circle", "Stopped during observation", rollback.detail());
        }
        if (ok != null && window != null) {
            return new Outcome("info", "eye", "Observing", "Every health check must pass and the fault must not return until "
                    + "the period ends");
        }
        DeploymentEvent failed = last(events, Kind.DEPLOY_FAILED);
        if (failed != null) {
            return new Outcome("danger", "x-circle", "Never observed", failed.detail());
        }
        return null;
    }

    /** The rollback's result (FR-20, D-04), or null when nothing was rolled back. */
    static Outcome rollback(List<DeploymentEvent> events) {
        DeploymentEvent started = last(events, Kind.ROLLBACK_STARTED);
        if (started == null) {
            DeploymentEvent healed = last(events, Kind.HEALED);
            DeploymentEvent backup = last(events, Kind.BACKUP_SAVED);
            return healed == null ? null : new Outcome("neutral", "check-circle", "Rollback not needed",
                    "The release healed" + (backup == null ? "." : "; the backup of " + backup.version() + " is kept, unused."));
        }
        DeploymentEvent verified = last(events, Kind.ROLLBACK_VERIFIED);
        DeploymentEvent unverified = last(events, Kind.ROLLBACK_UNVERIFIED);
        if (unverified != null) {
            return new Outcome("danger", "alert-circle", "Rollback not verified", "Restoring " + unverified.version()
                    + " could not be confirmed: " + unverified.detail());
        }
        if (verified != null) {
            return new Outcome("success", "rollback", "Rollback verified", "Restored " + verified.version() + ": " + verified.detail());
        }
        return new Outcome("warning", "rollback", "Restoring " + started.version(), "Waiting for /version to report it and for 3 "
                + "healthy checks in a row. Reason: " + started.detail());
    }

    private static DeploymentEvent last(List<DeploymentEvent> events, Kind kind) {
        DeploymentEvent found = null;
        for (DeploymentEvent e : events) {
            if (e.kind() == kind) found = e;
        }
        return found;
    }

    /** Reads the bank's /version now (D-11: never cached). */
    public Running running() {
        Optional<BankRuntime.BankVersion> version = bank.version();
        return version.map(v -> new Running(v.version(), v.jarSha256(), clock.instant())).orElse(null);
    }

    /** "Queued #n" for each cycle in the deployment queue (D-05). */
    public Map<Long, Integer> queuePositions() {
        Map<Long, Integer> positions = new HashMap<>();
        List<WorkQueue.WorkItem> queue = work.deploymentQueue();
        for (int i = 0; i < queue.size(); i++) {
            positions.put(queue.get(i).cycleId(), i + 1);
        }
        return positions;
    }

    /** Cycles whose rollback could not be verified (D-04), flagged in red. */
    public Set<Long> unverifiedRollbacks() {
        return new HashSet<>(jdbc.sql("""
                SELECT e.cycle_id FROM deployment_event e
                WHERE e.kind = 'ROLLBACK_UNVERIFIED'
                  AND e.id = (SELECT max(id) FROM deployment_event WHERE cycle_id = e.cycle_id)""")
                .query(Long.class).list());
    }

    public Duration observationPeriod() {
        return properties.observationPeriod();
    }
}
