package coral.deployment;

import static coral.lifecycle.LifecycleService.SYSTEM;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import coral.audit.AuditLog;
import coral.config.CoralProperties;
import coral.deployment.BankRuntime.BankVersion;
import coral.deployment.DeploymentEvents.DeploymentEvent;
import coral.deployment.DeploymentEvents.Kind;
import coral.deployment.Releases.Release;
import coral.detection.EvidenceRepository;
import coral.detection.HealthObservations;
import coral.detection.HealthObservations.Observation;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleException;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.notification.AlertService;
import coral.repair.Patches;
import coral.repair.Patches.Patch;
import coral.sandbox.SandboxService;
import coral.worker.StageFailure;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;
import coral.worker.WorkQueue.WorkItem;

/**
 * Deploys, observes and rolls back releases, one at a time, on its own loop (FR-15 to FR-20, D-03, D-04, D-10, D-11).
 * Each pass does one of two things:
 * <ul>
 *   <li><b>A release is in flight</b> (a cycle is Deploying or Observing): move it on. Deploying waits for the new
 *   version's first healthy reply (then Observing) or fails and rolls back; Observing ends Healed after the full
 *   observation period with healthy checks and no recurrence, or rolls back; a rollback is verified (D-04).</li>
 *   <li><b>Nothing is in flight</b> and deployment is not paused: take the oldest queued patch (FIFO), re-validate it
 *   if the running release changed while it waited (D-03), save the running version and jar (FR-16), and switch the
 *   bank to the exact jar built from the validated source.</li>
 * </ul>
 * Pause only stops the second case. Detection, repair, review, observation and rollback carry on (D-07). Every step is
 * recorded as an append-only deployment event, and the state is read back from those records on each pass, so a
 * restart picks up where it was: a deployment in progress rolls back and an observation period starts again (D-02).
 */
@Component
public class ReleaseManager {

    private static final Logger log = LoggerFactory.getLogger(ReleaseManager.class);
    private static final Duration RETRY_AFTER = Duration.ofSeconds(30);
    static final String FAIL_NEXT_DEPLOY = "fail-next-deploy";
    static final String FAIL_NEXT_RESTORE = "fail-next-restore";

    /** Where an in-flight release stands, read from its deployment events. */
    enum Phase { STARTING, WAITING_FOR_HEALTH, OBSERVING, ROLLING_BACK }

    private final RepairCycleRepository cycles;
    private final LifecycleService lifecycle;
    private final WorkQueue work;
    private final DeploymentControl control;
    private final DeploymentEvents events;
    private final Releases releases;
    private final ReleaseStore store;
    private final BankRuntime bank;
    private final SandboxService sandbox;
    private final Patches patches;
    private final HealthObservations health;
    private final EvidenceRepository evidence;
    private final ObservationWindows windows;
    private final CoralProperties coral;
    private final DeploymentProperties properties;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    private boolean recovered;
    private Instant notBefore = Instant.MIN;
    private String lastWait;

    public ReleaseManager(RepairCycleRepository cycles, LifecycleService lifecycle, WorkQueue work, DeploymentControl control,
                          DeploymentEvents events, Releases releases, ReleaseStore store, BankRuntime bank,
                          SandboxService sandbox, Patches patches, HealthObservations health, EvidenceRepository evidence,
                          ObservationWindows windows, CoralProperties coral, DeploymentProperties properties, AuditLog audit,
                          TransactionTemplate tx, Clock clock) {
        this.cycles = cycles;
        this.lifecycle = lifecycle;
        this.work = work;
        this.control = control;
        this.events = events;
        this.releases = releases;
        this.store = store;
        this.bank = bank;
        this.sandbox = sandbox;
        this.patches = patches;
        this.health = health;
        this.evidence = evidence;
        this.windows = windows;
        this.coral = coral;
        this.properties = properties;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /** One pass of the release loop. The first pass after a start recovers what a restart interrupted. Never throws. */
    public synchronized void tick() {
        try {
            if (!recovered) {
                recover();
                recovered = true;
            }
            Optional<RepairCycle> active = inFlight();
            if (active.isPresent()) {
                advance(active.get());
            } else {
                startNext();
            }
        } catch (RuntimeException e) {
            log.error("Release loop pass failed", e);
        }
    }

    // ---- Restart recovery (D-02) ------------------------------------------------------------------------------

    /**
     * After a restart: a queued deployment that had not changed the bank keeps its place; a cycle that was Deploying
     * rolls back; an interrupted rollback restores the saved jar again; an Observing cycle starts its period again.
     */
    public synchronized void recover() {
        for (WorkItem item : work.running(Set.of(WorkKind.DEPLOY))) {
            RepairCycle cycle = lifecycle.get(item.cycleId());
            if (cycle.status() == CycleStatus.DEPLOYING || cycle.status() == CycleStatus.OBSERVING) {
                work.close(item.id(), "FAILED", "interrupted by a CORAL restart during the deployment");
            } else if (!cycle.status().isFinal()) {
                work.requeue(item.id(), "interrupted by a CORAL restart before the bank was changed");
                audit.record(cycle.id(), SYSTEM, "WORK_RECOVERED", "The deployment was interrupted by a restart before the bank "
                        + "was changed; the patch keeps its place in the queue");
            } else {
                work.close(item.id(), "CANCELLED", "interrupted by a restart; the cycle had already finished");
            }
        }
        for (RepairCycle cycle : cycles.withStatus(List.of(CycleStatus.DEPLOYING, CycleStatus.OBSERVING))) {
            Phase phase = phaseOf(cycle);
            if (phase == Phase.ROLLING_BACK) {
                audit.record(cycle.id(), SYSTEM, "ROLLBACK_RESUMED", "CORAL restarted during the rollback; the saved jar is restored again");
                restore(cycle, reasonOfRollback(cycle) + " (restore repeated after a CORAL restart)");
            } else if (cycle.status() == CycleStatus.DEPLOYING) {
                audit.record(cycle.id(), SYSTEM, "DEPLOYMENT_INTERRUPTED", "CORAL restarted during the deployment (D-02)");
                rollback(cycle, "CORAL restarted during the deployment (D-02)");
            } else {
                Instant now = clock.instant();
                windows.start(cycle.id(), now, "CORAL restarted during observation, so the period starts again (D-02)");
                audit.record(cycle.id(), SYSTEM, "OBSERVATION_RESTARTED", "CORAL restarted during observation; the "
                        + CoralProperties.human(coral.observationPeriod()) + " period starts again at " + now);
            }
        }
    }

    // ---- Starting the next deployment ------------------------------------------------------------------------

    private void startNext() {
        if (control.isPaused() || clock.instant().isBefore(notBefore)) {
            return;
        }
        Optional<WorkItem> next = work.oldestPending(Set.of(WorkKind.DEPLOY));
        if (next.isEmpty()) {
            return;
        }
        Optional<BankVersion> running = bank.version();
        if (running.isEmpty()) {
            waiting(next.get().cycleId(), "the bank's /version does not answer, so the queued deployment waits");
            return;
        }
        WorkItem item = next.get();
        if (!work.claim(item.id())) {
            return;
        }
        try {
            if (deploy(item, running.get())) {
                work.finish(item.id());
            }
        } catch (LifecycleException e) {
            // Paused or busy since the check, or the cycle moved on: the patch keeps its place.
            log.info("Deployment for cycle #{} did not start: {}", item.cycleId(), e.getMessage());
            putBack(item, e.getMessage());
        } catch (StageFailure e) {
            putBack(item, e.getMessage());
            waiting(item.cycleId(), "the deployment could not start: " + e.getMessage());
        }
    }

    /** Deploys one queued patch. Returns false when the item went back into the queue. */
    private boolean deploy(WorkItem item, BankVersion running) {
        RepairCycle cycle = lifecycle.get(item.cycleId());
        Patch patch = patches.latestFor(cycle.id()).orElseThrow(() -> new StageFailure("the cycle has no patch"));
        boolean approved = cycle.status() == CycleStatus.AWAITING_APPROVAL;
        if (!(cycle.status() == CycleStatus.VALIDATING || approved && lifecycle.approvalFor(cycle.id()).isPresent())) {
            work.close(item.id(), "CANCELLED", "the cycle is " + cycle.status() + ", not ready to deploy");
            return false;
        }
        Release release = releases.validated(patch.id(), running.version()).orElse(null);
        if (release == null) {
            release = revalidated(cycle, patch, running, approved);
            if (release == null) {
                work.close(item.id(), "DONE", "re-validation failed");
                return false;
            }
        }
        saveRunningVersion(cycle, patch, running);
        lifecycle.startDeployment(cycle.id());
        events.record(cycle.id(), patch.id(), Kind.DEPLOY_STARTED, release.revision(), "Switching the bank from "
                + running.version() + " to " + release.revision() + ": jar sha256 " + release.jarSha256() + ", built and tested in "
                + "validation run #" + release.validationRunId() + " from patch " + patch.id() + " on " + release.baseRevision());
        try {
            bank.install(store.jar(release.jarSha256()), release.revision());
            if (demoFlag(FAIL_NEXT_DEPLOY, cycle.id())) {
                throw new StageFailure("the bank restart was made to fail by the demo flag " + FAIL_NEXT_DEPLOY);
            }
            bank.start();
            log.info("Cycle #{}: deploying {} (was {})", cycle.id(), release.revision(), running.version());
        } catch (StageFailure e) {
            log.warn("Cycle #{}: deployment failed: {}", cycle.id(), e.getMessage());
            rollback(lifecycle.get(cycle.id()), "deployment failed: " + e.getMessage());
        }
        return true;
    }

    /**
     * D-03. The running release is not the one the patch was validated on: re-apply the same diff to it and run the
     * full validation again. On success the new release deploys and any approval carries forward, since the reviewed
     * change is the same. On a conflict, failure or timeout, a Low-risk patch is one failed attempt (back to
     * Repairing, within the attempt limit); an approved patch ends Unresolved and the operators are emailed.
     */
    private Release revalidated(RepairCycle cycle, Patch patch, BankVersion running, boolean approved) {
        audit.record(cycle.id(), SYSTEM, "REVALIDATION_STARTED", "The bank now runs " + running.version() + ", not "
                + patch.baseVersion() + "; re-validating the same diff (patch " + patch.id() + ") on it");
        SandboxService.Revalidation result = sandbox.revalidate(cycle.id(), patch, running.version());
        if (result.passed()) {
            Release release = releases.find(result.releaseId()).orElseThrow();
            if (approved) {
                lifecycle.approvalFor(cycle.id()).ifPresent(review -> audit.record(cycle.id(), SYSTEM, "APPROVAL_CARRIED_FORWARD",
                        "Approval by " + review.reviewedBy() + " of patch " + patch.id() + " still applies: the same diff "
                                + "passed validation on " + running.version()));
            }
            return release;
        }
        String reason = "re-validation on " + running.version() + " failed: " + result.summary();
        if (approved) {
            lifecycle.transition(cycle.id(), CycleStatus.AWAITING_APPROVAL, CycleStatus.UNRESOLVED, SYSTEM,
                    "The " + AlertService.APPROVED_PATCH_INVALID + " (" + reason + ")");
        } else {
            lifecycle.recordFailedAttempt(cycle.id(), reason);
        }
        return null;
    }

    /** FR-16: before switching, read the running version, keep its runnable jar and append BACKUP_SAVED. */
    private void saveRunningVersion(RepairCycle cycle, Patch patch, BankVersion running) {
        String sha = running.jarSha256();
        if (sha == null || !sha.matches("[0-9a-f]{64}")) {
            throw new StageFailure("the bank's /version gives no jar checksum, so its jar cannot be saved");
        }
        String how = "already kept";
        if (!store.has(sha)) {
            Path incoming = store.folder().resolve("incoming-" + UUID.randomUUID().toString().substring(0, 8) + ".jar");
            try {
                Files.createDirectories(store.folder());
                bank.copyRunningJar(incoming);
                store.keep(incoming, sha);
                how = "copied from the bank";
            } catch (IOException e) {
                throw new StageFailure("could not save the running jar: " + e.getMessage(), e);
            } finally {
                try {
                    Files.deleteIfExists(incoming);
                } catch (IOException ignored) {
                    // a leftover temp file is harmless
                }
            }
        }
        String detail = "Running release " + running.version() + ", jar sha256 " + sha + " (" + how + ", releases/" + sha + ".jar)";
        tx.executeWithoutResult(status -> {
            releases.insertBackup(running.version(), sha, cycle.id());
            events.record(cycle.id(), patch.id(), Kind.BACKUP_SAVED, running.version(), detail);
        });
    }

    // ---- Moving an in-flight release on ----------------------------------------------------------------------

    private void advance(RepairCycle cycle) {
        switch (phaseOf(cycle)) {
            case STARTING -> rollback(cycle, "the deployment stopped before the bank was switched");
            case WAITING_FOR_HEALTH -> waitForHealth(cycle);
            case OBSERVING -> observe(cycle);
            case ROLLING_BACK -> verifyRollback(cycle);
        }
    }

    /** Deploying: observation starts when the new version first answers healthy (D-10). */
    private void waitForHealth(RepairCycle cycle) {
        DeploymentEvent started = last(cycle.id(), Kind.DEPLOY_STARTED).orElseThrow();
        String expected = started.version();
        Optional<String> stopped = bank.stopped();
        if (stopped.isPresent()) {
            rollback(cycle, "deployment failed: " + stopped.get());
            return;
        }
        Optional<BankVersion> version = bank.version();
        if (version.isPresent() && bank.healthy()) {
            if (!version.get().version().equals(expected)) {
                rollback(cycle, "deployment failed: the bank answered healthy as " + version.get().version() + ", not " + expected);
                return;
            }
            Instant now = clock.instant();
            tx.executeWithoutResult(status -> {
                events.record(cycle.id(), started.patchId(), Kind.DEPLOY_OK, expected, "First healthy reply from " + expected);
                windows.start(cycle.id(), now, "the new version first answered healthy");
                lifecycle.transition(cycle.id(), CycleStatus.DEPLOYING, CycleStatus.OBSERVING, SYSTEM, expected
                        + " answered healthy; observing for " + CoralProperties.human(coral.observationPeriod()));
            });
            log.info("Cycle #{}: {} is up; observing for {}", cycle.id(), expected, CoralProperties.human(coral.observationPeriod()));
            return;
        }
        if (clock.instant().isAfter(started.occurredAt().plus(coral.stageTimeLimit()))) {
            rollback(cycle, "deployment failed: " + expected + " did not answer healthy within the stage time limit ("
                    + CoralProperties.human(coral.stageTimeLimit()) + ")");
        }
    }

    /**
     * Observing (FR-19, FR-20, D-10): any failed health check or new evidence of the same fault since the new version
     * first answered healthy rolls back; the full period with healthy checks and no recurrence makes it Healed.
     */
    private void observe(RepairCycle cycle) {
        ObservationWindows.Window first = windows.first(cycle.id()).orElse(null);
        ObservationWindows.Window current = windows.latest(cycle.id()).orElse(null);
        if (first == null) {
            Instant now = clock.instant();
            windows.start(cycle.id(), now, "observation had no recorded start");
            return;
        }
        List<Observation> checks = health.since(first.startedAt());
        Optional<Observation> failed = checks.stream().filter(c -> !c.ok()).findFirst();
        if (failed.isPresent()) {
            rollback(cycle, "a health check failed during observation at " + failed.get().checkedAt() + " ("
                    + failed.get().detail() + ")");
            return;
        }
        Optional<EvidenceRepository.Evidence> again = evidence.firstLoggedAfter(cycle.id(), first.startedAt());
        if (again.isPresent()) {
            EvidenceRepository.Evidence e = again.get();
            rollback(cycle, "the original fault came back during observation at " + e.loggedAt() + " ("
                    + (e.exception() != null ? e.exception() : e.message()) + ")");
            return;
        }
        Instant now = clock.instant();
        Duration period = coral.observationPeriod();
        if (now.isBefore(current.startedAt().plus(period))) {
            return;
        }
        long healthy = checks.stream().filter(c -> c.checkedAt().isAfter(current.startedAt())).count();
        long needed = Math.max(1, period.toMillis() / coral.healthCheckInterval().toMillis());
        if (healthy < needed) {
            return; // the period has passed, but not every check in it has been taken yet
        }
        String version = last(cycle.id(), Kind.DEPLOY_OK).map(DeploymentEvent::version).orElse(null);
        String note = "Observed for " + CoralProperties.human(period) + ": " + healthy + " healthy checks, no recurrence";
        tx.executeWithoutResult(status -> {
            events.record(cycle.id(), last(cycle.id(), Kind.DEPLOY_STARTED).map(DeploymentEvent::patchId).orElse(null),
                    Kind.HEALED, version, note);
            lifecycle.transition(cycle.id(), CycleStatus.OBSERVING, CycleStatus.HEALED, SYSTEM, note + " on " + version);
        });
        log.info("Cycle #{} healed on {}", cycle.id(), version);
    }

    // ---- Rollback (FR-20, D-04) ------------------------------------------------------------------------------

    /** Records why the release failed and restores the saved jar. The cycle stays put until the restore is verified. */
    void rollback(RepairCycle cycle, String reason) {
        boolean deploying = cycle.status() == CycleStatus.DEPLOYING;
        Optional<DeploymentEvent> started = last(cycle.id(), Kind.DEPLOY_STARTED);
        if (deploying && last(cycle.id(), Kind.DEPLOY_FAILED).isEmpty()) {
            events.record(cycle.id(), started.map(DeploymentEvent::patchId).orElse(null), Kind.DEPLOY_FAILED,
                    started.map(DeploymentEvent::version).orElse(null), reason);
        }
        restore(cycle, reason);
    }

    private void restore(RepairCycle cycle, String reason) {
        Release backup = releases.backupFor(cycle.id()).orElse(null);
        Long patchId = last(cycle.id(), Kind.DEPLOY_STARTED).map(DeploymentEvent::patchId).orElse(null);
        if (backup == null || !store.has(backup.jarSha256())) {
            events.record(cycle.id(), patchId, Kind.ROLLBACK_STARTED, backup == null ? null : backup.revision(), reason);
            unverified(cycle, reason, "no saved jar to restore");
            return;
        }
        events.record(cycle.id(), patchId, Kind.ROLLBACK_STARTED, backup.revision(), reason);
        log.warn("Cycle #{}: rolling back to {}: {}", cycle.id(), backup.revision(), reason);
        try {
            bank.install(store.jar(backup.jarSha256()), backup.revision());
            if (demoFlag(FAIL_NEXT_RESTORE, cycle.id())) {
                throw new StageFailure("the bank restart was made to fail by the demo flag " + FAIL_NEXT_RESTORE);
            }
            bank.start();
        } catch (StageFailure e) {
            unverified(cycle, reason, "the restore failed: " + e.getMessage());
        }
    }

    /** D-04: verified when /version equals the saved version and the latest checks pass, within one stage time limit. */
    private void verifyRollback(RepairCycle cycle) {
        DeploymentEvent started = last(cycle.id(), Kind.ROLLBACK_STARTED).orElseThrow();
        String expected = started.version();
        Optional<BankVersion> version = bank.version();
        boolean versionOk = version.isPresent() && version.get().version().equals(expected);
        List<Observation> checks = health.since(started.occurredAt());
        int n = properties.verifyChecks();
        boolean checksOk = checks.size() >= n && checks.subList(checks.size() - n, checks.size()).stream().allMatch(Observation::ok);
        if (versionOk && checksOk) {
            String how = "/version is " + expected + " and the last " + n + " health checks passed";
            tx.executeWithoutResult(status -> {
                events.record(cycle.id(), started.patchId(), Kind.ROLLBACK_VERIFIED, expected, how);
                lifecycle.transition(cycle.id(), null, CycleStatus.ROLLED_BACK, SYSTEM, "Rolled back to " + expected
                        + " because " + started.detail() + ". Verified: " + how);
            });
            log.info("Cycle #{}: rollback to {} verified", cycle.id(), expected);
            return;
        }
        Optional<String> stopped = bank.stopped();
        boolean late = clock.instant().isAfter(started.occurredAt().plus(coral.stageTimeLimit()));
        if (late || stopped.isPresent() && stopped.get().contains("exited")) {
            String why = (stopped.map(s -> s + "; ").orElse(""))
                    + "/version " + (version.map(v -> "is " + v.version()).orElse("did not answer")) + " (expected " + expected + ")"
                    + "; " + checks.stream().filter(Observation::ok).count() + " of " + checks.size()
                    + " health checks since the restore passed" + (late ? ", within the stage time limit ("
                    + CoralProperties.human(coral.stageTimeLimit()) + ")" : "");
            unverified(cycle, started.detail(), why);
        }
    }

    /**
     * D-04 (provisional, awaiting the team's decision): an unverifiable restore still ends Rolled Back, with a
     * ROLLBACK_UNVERIFIED record giving the reason; CORAL pauses deployment as {@code system} and the email starts
     * with "ACTION NEEDED: rollback not verified".
     */
    private void unverified(RepairCycle cycle, String reason, String why) {
        DeploymentEvent started = last(cycle.id(), Kind.ROLLBACK_STARTED).orElse(null);
        String expected = started == null ? null : started.version();
        tx.executeWithoutResult(status -> {
            events.record(cycle.id(), started == null ? null : started.patchId(), Kind.ROLLBACK_UNVERIFIED, expected, why);
            control.pause(SYSTEM);
            audit.record(cycle.id(), SYSTEM, "DEPLOYMENT_PAUSED_BY_SYSTEM", "Rollback not verified: " + why);
            lifecycle.transition(cycle.id(), null, CycleStatus.ROLLED_BACK, SYSTEM, "Rolled back to " + expected
                    + " because " + reason + ". Rollback not verified: " + why + ". Deployment is paused until an operator resumes it");
        });
        log.error("Cycle #{}: rollback NOT verified: {}. Deployment paused.", cycle.id(), why);
    }

    // ---- Helpers ---------------------------------------------------------------------------------------------

    /** The cycle that is Deploying or Observing; there is at most one, because only this loop starts deployments. */
    private Optional<RepairCycle> inFlight() {
        return cycles.withStatus(List.of(CycleStatus.DEPLOYING, CycleStatus.OBSERVING)).stream().findFirst();
    }

    Phase phaseOf(RepairCycle cycle) {
        List<DeploymentEvent> all = events.forCycle(cycle.id());
        Kind last = null;
        for (DeploymentEvent e : all) {
            if (e.kind() == Kind.DEPLOY_STARTED || e.kind() == Kind.DEPLOY_OK || e.kind() == Kind.DEPLOY_FAILED
                    || e.kind() == Kind.ROLLBACK_STARTED) {
                last = e.kind();
            }
        }
        if (last == Kind.ROLLBACK_STARTED) {
            return Phase.ROLLING_BACK;
        }
        if (cycle.status() == CycleStatus.OBSERVING) {
            return Phase.OBSERVING;
        }
        return last == Kind.DEPLOY_STARTED ? Phase.WAITING_FOR_HEALTH : Phase.STARTING;
    }

    private String reasonOfRollback(RepairCycle cycle) {
        return last(cycle.id(), Kind.ROLLBACK_STARTED).map(DeploymentEvent::detail).orElse("rollback");
    }

    private Optional<DeploymentEvent> last(long cycleId, Kind kind) {
        List<DeploymentEvent> all = events.forCycle(cycleId).stream().filter(e -> e.kind() == kind).toList();
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
    }

    private void putBack(WorkItem item, String why) {
        if (!work.requeue(item.id(), why)) {
            work.close(item.id(), "FAILED", why);
        }
    }

    /** Logs and audits a reason for waiting once, and retries a little later rather than on every pass. */
    private void waiting(long cycleId, String why) {
        notBefore = clock.instant().plus(RETRY_AFTER);
        if (!why.equals(lastWait)) {
            log.warn("Deployment waits: {}", why);
            audit.record(cycleId, SYSTEM, "DEPLOYMENT_WAITING", why);
            lastWait = why;
        }
    }

    /** A one-shot demo flag (S7, S7b): a file in the demo folder, removed when used. */
    private boolean demoFlag(String name, long cycleId) {
        Path flag = properties.demoDir().resolve(name);
        try {
            if (Files.deleteIfExists(flag)) {
                audit.record(cycleId, SYSTEM, "DEMO_FLAG_USED", name);
                log.warn("Demo flag {} used for cycle #{}", name, cycleId);
                return true;
            }
        } catch (IOException e) {
            log.warn("Could not read the demo flag {}: {}", name, e.getMessage());
        }
        return false;
    }
}
