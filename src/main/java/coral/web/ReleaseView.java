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
                               Instant observationEnds, List<Notifications.Notification> emails) {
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
        ObservationWindows.Window window = windows.latest(cycleId).orElse(null);
        Instant ends = window == null ? null : window.startedAt().plus(properties.observationPeriod());
        return new CycleRelease(riskReason, patchRun, List.copyOf(baselineTests.expectedFor(cycleId)), cycleReleases,
                deployed, backup, all, unverified, window, ends, notifications.forCycle(cycleId));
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
