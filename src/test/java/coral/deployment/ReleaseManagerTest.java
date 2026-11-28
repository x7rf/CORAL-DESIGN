package coral.deployment;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.MutableClock;
import coral.TestDatabase;
import coral.audit.AuditLog;
import coral.auth.OperatorService;
import coral.deployment.DeploymentEvents.DeploymentEvent;
import coral.deployment.DeploymentEvents.Kind;
import coral.detection.EvidenceRepository;
import coral.detection.HealthObservations;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.lifecycle.StatusChange;
import coral.notification.MailDelivery;
import coral.notification.Notifications;
import coral.notification.OperatorEmails;
import coral.repair.FakeRepairModel;
import coral.repair.FakeValidator;
import coral.repair.Patches;
import coral.repair.RepairFixtures;
import coral.repair.RepairService;
import coral.sandbox.SandboxService;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;

/**
 * Prompt 06's release path, deterministically: the real repair stages, risk rules, lifecycle, queue, release manager,
 * records and alerts, with a canned Gemini, a scripted validator, a fake bank container and a clock the test moves.
 */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class ReleaseManagerTest {

    private static final String DB = TestDatabase.freshUrl("release");
    private static final Path DEMO = Path.of("target", "test-work", "demo-" + System.nanoTime());
    private static final String APPROVER = "ops.approver";

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
        registry.add("coral.sandbox.work-dir", () -> "target/test-work/release-" + System.nanoTime());
        registry.add("coral.deployment.demo-dir", DEMO::toString);
    }

    /** Alert emails as a mail server would receive them. */
    static class Outbox implements MailDelivery.Sender {
        final List<Notifications.Notification> sent = new ArrayList<>();

        @Override public boolean configured() {
            return true;
        }

        @Override public synchronized void send(Notifications.Notification n, String from) {
            sent.add(n);
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean @Primary FakeRepairModel fakeModel() {
            return new FakeRepairModel();
        }

        @Bean @Primary FakeValidator fakeValidator() {
            return new FakeValidator();
        }

        @Bean @Primary FakeBank fakeBank() {
            return FakeBank.runningSourceFolder(Path.of("bank"));
        }

        @Bean @Primary MutableClock mutableClock() {
            return new MutableClock();
        }

        @Bean @Primary Outbox outbox() {
            return new Outbox();
        }
    }

    @Autowired ReleaseManager manager;
    @Autowired FakeBank bank;
    @Autowired FakeRepairModel model;
    @Autowired FakeValidator validator;
    @Autowired MutableClock clock;
    @Autowired Outbox outbox;
    @Autowired MailDelivery mail;
    @Autowired LifecycleService lifecycle;
    @Autowired RepairCycleRepository cycles;
    @Autowired WorkQueue work;
    @Autowired DeploymentControl control;
    @Autowired DeploymentEvents events;
    @Autowired Releases releases;
    @Autowired ReleaseStore store;
    @Autowired HealthObservations health;
    @Autowired EvidenceRepository evidence;
    @Autowired ObservationWindows windows;
    @Autowired Patches patches;
    @Autowired AuditLog audit;
    @Autowired Notifications notifications;
    @Autowired RepairService repair;
    @Autowired SandboxService sandbox;
    @Autowired coral.notification.AlertService.Settings alertSettings;

    RepairFixtures fixtures;

    @BeforeAll
    static void operators(@Autowired OperatorService operators, @Autowired OperatorEmails emails, @Autowired MutableClock clock) {
        operators.create(APPROVER, "correct horse battery", SYSTEM);
        operators.create("ops.second", "correct horse battery", SYSTEM);
        emails.set(APPROVER, "approver@example.test", clock.instant());
        emails.set("ops.second", "second@example.test", clock.instant());
    }

    @BeforeEach
    void reset() throws Exception {
        fixtures = new RepairFixtures(lifecycle, evidence, repair, sandbox, work);
        model.reset();
        validator.reset();
        bank.reset(Path.of("bank"));
        outbox.sent.clear();
        control.resume(APPROVER);
        Files.createDirectories(DEMO);
        manager.tick(); // the first pass is the startup recovery
    }

    @AfterEach
    void cleanUp() {
        control.resume(APPROVER);
        for (RepairCycle c : cycles.withStatus(List.of(CycleStatus.DEPLOYING, CycleStatus.OBSERVING))) {
            lifecycle.transition(c.id(), null, CycleStatus.ROLLED_BACK, SYSTEM, "test cleanup");
        }
        for (RepairCycle c : cycles.withStatus(List.of(CycleStatus.DETECTED, CycleStatus.LOCALIZED, CycleStatus.REPAIRING,
                CycleStatus.VALIDATING, CycleStatus.AWAITING_APPROVAL))) {
            lifecycle.transition(c.id(), null, CycleStatus.UNRESOLVED, SYSTEM, "test cleanup");
        }
    }

    // ---- Low risk heals ---------------------------------------------------------------------------------------

    @Test
    void aLowRiskFixDeploysTheExactValidatedJarAndHealsAfterTheFullPeriod() {
        String before = bank.runningVersion();
        String imageJar = bank.runningJarSha();
        long id = queuedLowRisk();
        Releases.Release validated = releases.latestValidated(patches.latestFor(id).orElseThrow().id()).orElseThrow();
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.VALIDATING);

        manager.tick(); // backup, then switch
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.DEPLOYING);
        assertThat(bank.installs).containsExactly(new FakeBank.Install(validated.revision(), validated.jarSha256()));
        List<DeploymentEvent> started = events.forCycle(id);
        assertThat(started).extracting(DeploymentEvent::kind).containsExactly(Kind.BACKUP_SAVED, Kind.DEPLOY_STARTED);
        assertThat(started.getFirst().version()).as("FR-16: the version read just before").isEqualTo(before);
        assertThat(started.getFirst().occurredAt()).isBeforeOrEqualTo(started.get(1).occurredAt());
        Releases.Release backup = releases.backupFor(id).orElseThrow();
        assertThat(backup.jarSha256()).isEqualTo(imageJar);
        assertThat(store.has(imageJar)).as("the running jar is kept for rollback").isTrue();

        manager.tick(); // the new version answers healthy
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.OBSERVING);
        assertThat(bank.runningVersion()).isEqualTo(validated.revision());
        Instant start = windows.latest(id).orElseThrow().startedAt();

        observeHealthy(11);
        assertThat(lifecycle.get(id).status()).as("not before the full period").isEqualTo(CycleStatus.OBSERVING);
        observeHealthy(1);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.HEALED);
        assertThat(events.forCycle(id)).extracting(DeploymentEvent::kind)
                .containsExactly(Kind.BACKUP_SAVED, Kind.DEPLOY_STARTED, Kind.DEPLOY_OK, Kind.HEALED);
        assertThat(cycles.history(id).getFirst().note()).isEqualTo("Observed for 2m: 12 healthy checks, no recurrence on " + validated.revision());
        assertThat(cycles.history(id).getFirst().changedAt()).isAfterOrEqualTo(start.plus(Duration.ofMinutes(2)));
        assertThat(notifications.forCycle(id)).as("no alert for a Low-risk heal").isEmpty();
    }

    // ---- Approval, rejection and the queue --------------------------------------------------------------------

    @Test
    void anApprovedHighRiskFixDeploysUnderTheApproversNameAndHeals() {
        long id = awaitingHighRisk();
        assertThat(notifications.forCycle(id)).extracting(Notifications.Notification::recipient)
                .containsExactlyInAnyOrder("approver@example.test", "second@example.test");
        assertThat(notifications.forCycle(id).getFirst().subject()).isEqualTo("CORAL cycle #" + id + " is awaiting approval");
        assertThat(notifications.forCycle(id).getFirst().body()).contains("Reason: High: the fault is Unmatched",
                "http://localhost:8080/cycles/" + id);
        manager.tick();
        assertThat(lifecycle.get(id).status()).as("nothing deploys before approval").isEqualTo(CycleStatus.AWAITING_APPROVAL);

        long patch = patches.latestFor(id).orElseThrow().id();
        lifecycle.approve(id, patch, APPROVER);
        manager.tick();
        StatusChange deploying = cycles.history(id).getFirst();
        assertThat(deploying.toStatus()).isEqualTo(CycleStatus.DEPLOYING);
        assertThat(deploying.changedBy()).isEqualTo(APPROVER);
        manager.tick();
        observeHealthy(12);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.HEALED);
    }

    @Test
    void aRejectionNeedsAReasonEndsUnresolvedUnderTheOperatorAndEmailsEveryone() {
        long id = awaitingHighRisk();
        long patch = patches.latestFor(id).orElseThrow().id();
        lifecycle.reject(id, patch, APPROVER, "The patch hides the real data problem");
        assertThat(lifecycle.reject(id, patch, APPROVER, "The patch hides the real data problem").recorded()).isFalse();

        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(cycles.history(id).getFirst().changedBy()).isEqualTo(APPROVER);
        assertThat(work.deploymentQueue()).extracting(WorkQueue.WorkItem::cycleId).doesNotContain(id);
        assertThat(notifications.forCycle(id)).extracting(Notifications.Notification::subject)
                .contains("CORAL cycle #" + id + " is unresolved");
        while (mail.deliverPending() > 0) {
            // send everything pending, including other tests' alerts
        }
        assertThat(outbox.sent).filteredOn(n -> n.cycleId() == id).extracting(Notifications.Notification::recipient)
                .containsExactlyInAnyOrder("approver@example.test", "second@example.test", "approver@example.test", "second@example.test");
        assertThat(notifications.forCycle(id)).allSatisfy(n -> assertThat(n.state()).isEqualTo(Notifications.State.SENT));
        assertThat(mail.deliverPending()).as("a repeated delivery sends nothing").isZero();
        MailDelivery afterRestart = new MailDelivery(notifications, outbox, alertSettings, clock);
        assertThat(afterRestart.deliverPending()).as("a restart sends nothing again").isZero();
        assertThat(outbox.sent).filteredOn(n -> n.cycleId() == id).hasSize(4);
    }

    @Test
    void pauseStopsTheNextDeploymentWhileTheQueueKeepsItsOrderAndOneReleaseRunsAtATime() {
        control.pause(APPROVER);
        long first = queuedLowRisk();
        long second = queuedLowRisk();
        manager.tick();
        assertThat(lifecycle.get(first).status()).isEqualTo(CycleStatus.VALIDATING);
        assertThat(work.deploymentQueue()).extracting(WorkQueue.WorkItem::cycleId).containsExactly(first, second);

        control.resume(APPROVER);
        manager.tick();
        assertThat(lifecycle.get(first).status()).isEqualTo(CycleStatus.DEPLOYING);
        control.pause(APPROVER);
        manager.tick(); // a pause does not stop the deployment in progress
        assertThat(lifecycle.get(first).status()).isEqualTo(CycleStatus.OBSERVING);
        control.resume(APPROVER);
        manager.tick();
        assertThat(lifecycle.get(second).status()).as("one release at a time").isEqualTo(CycleStatus.VALIDATING);
        observeHealthy(12);
        assertThat(lifecycle.get(first).status()).isEqualTo(CycleStatus.HEALED);
        validator.then(FakeValidator.candidatePasses()); // the second patch was validated on the old release (D-03)
        manager.tick();
        assertThat(lifecycle.get(second).status()).isEqualTo(CycleStatus.DEPLOYING);
        manager.tick();
        observeHealthy(12);
    }

    // ---- D-03: a patch that waited while the release changed ----------------------------------------------------

    @Test
    void aStaleApprovedPatchIsRevalidatedOnTheRunningReleaseAndItsApprovalCarriesForward() {
        long low = queuedLowRisk();
        long high = awaitingHighRisk();
        long patch = patches.latestFor(high).orElseThrow().id();
        lifecycle.approve(high, patch, APPROVER);
        healNext(low);
        String running = bank.runningVersion();
        assertThat(patches.latestFor(high).orElseThrow().baseVersion()).isNotEqualTo(running);

        validator.then(FakeValidator.suitePasses(true));
        manager.tick();
        assertThat(lifecycle.get(high).status()).isEqualTo(CycleStatus.DEPLOYING);
        assertThat(cycles.history(high).getFirst().changedBy()).isEqualTo(APPROVER);
        Releases.Release rebuilt = releases.validated(patch, running).orElseThrow();
        assertThat(bank.installs.getLast()).isEqualTo(new FakeBank.Install(rebuilt.revision(), rebuilt.jarSha256()));
        assertThat(events.forCycle(high).getFirst().version()).as("backup of the newer release").isEqualTo(running);
        assertThat(audit.forCycle(high)).extracting(AuditLog.Event::action).contains("REVALIDATION_STARTED", "APPROVAL_CARRIED_FORWARD");
        assertThat(patches.eventsFor(patch)).extracting(Patches.PatchEvent::kind).contains("REVALIDATION_PASSED");
        manager.tick();
        observeHealthy(12);
        assertThat(lifecycle.get(high).status()).isEqualTo(CycleStatus.HEALED);
    }

    @Test
    void aStaleApprovedPatchThatFailsRevalidationEndsUnresolvedAndALowRiskOneIsRetried() {
        long low = queuedLowRisk();
        long high = awaitingHighRisk();
        lifecycle.approve(high, patches.latestFor(high).orElseThrow().id(), APPROVER);
        long lowAgain = queuedLowRisk();
        healNext(low);

        validator.then(FakeValidator.regressionFails(true));
        manager.tick();
        assertThat(lifecycle.get(high).status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(cycles.history(high).getFirst().note()).startsWith("The approved patch no longer valid on the current release (re-validation on");
        assertThat(notifications.forCycle(high)).extracting(Notifications.Notification::subject)
                .contains("CORAL cycle #" + high + " is unresolved: approved patch no longer valid on the current release");
        assertThat(bank.installs).hasSize(1);

        validator.then(FakeValidator.buildFails());
        manager.tick();
        RepairCycle retried = lifecycle.get(lowAgain);
        assertThat(retried.status()).as("a failed attempt: Gemini writes a new patch").isEqualTo(CycleStatus.REPAIRING);
        assertThat(retried.failedAttempts()).isEqualTo(1);
    }

    // ---- Rollback ---------------------------------------------------------------------------------------------

    @Test
    void aFailedHealthCheckDuringObservationRestoresTheSavedJarAndVerifiesIt() {
        String before = bank.runningVersion();
        long id = queuedLowRisk();
        manager.tick();
        manager.tick();
        observeHealthy(3);
        clock.advance(Duration.ofSeconds(10));
        health.record(clock.instant(), false, "non-OK (503)");
        manager.tick();
        assertThat(events.forCycle(id).getLast().kind()).isEqualTo(Kind.ROLLBACK_STARTED);
        assertThat(bank.runningVersion()).isEqualTo(before);
        assertThat(lifecycle.get(id).status()).as("Rolled Back only once verified").isEqualTo(CycleStatus.OBSERVING);

        observeHealthy(2);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.OBSERVING);
        observeHealthy(1);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.ROLLED_BACK);
        assertThat(events.forCycle(id).getLast()).satisfies(e -> {
            assertThat(e.kind()).isEqualTo(Kind.ROLLBACK_VERIFIED);
            assertThat(e.version()).isEqualTo(before);
        });
        assertThat(cycles.history(id).getFirst().note()).contains("a health check failed during observation", "Verified: /version is " + before);
        assertThat(notifications.forCycle(id)).extracting(Notifications.Notification::subject).contains("CORAL cycle #" + id + " was rolled back");
        assertThat(control.isPaused()).isFalse();
    }

    @Test
    void theOriginalFaultComingBackDuringObservationRollsBack() {
        long id = queuedLowRisk();
        manager.tick();
        manager.tick();
        clock.advance(Duration.ofSeconds(5));
        evidence.insert("test:recur:" + id, "bank.log", RepairFixtures.s1Entry(clock.instant()), clock.instant(), RepairFixtures.S1, id);
        manager.tick();
        assertThat(events.forCycle(id).getLast()).satisfies(e -> {
            assertThat(e.kind()).isEqualTo(Kind.ROLLBACK_STARTED);
            assertThat(e.detail()).startsWith("the original fault came back during observation");
        });
    }

    @Test
    void aFailedDeploymentRollsBackAndIsVerified() throws Exception {
        String before = bank.runningVersion();
        long id = queuedLowRisk();
        Files.writeString(DEMO.resolve(ReleaseManager.FAIL_NEXT_DEPLOY), "");
        manager.tick();
        assertThat(DEMO.resolve(ReleaseManager.FAIL_NEXT_DEPLOY)).as("one-shot").doesNotExist();
        assertThat(events.forCycle(id)).extracting(DeploymentEvent::kind)
                .containsExactly(Kind.BACKUP_SAVED, Kind.DEPLOY_STARTED, Kind.DEPLOY_FAILED, Kind.ROLLBACK_STARTED);
        assertThat(bank.runningVersion()).isEqualTo(before);
        observeHealthy(3);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.ROLLED_BACK);
        assertThat(cycles.history(id).get(0).fromStatus()).isEqualTo(CycleStatus.DEPLOYING);
    }

    @Test
    void anUnverifiableRestoreIsRolledBackFlaggedPausedAndAnActionNeededEmail() throws Exception {
        long id = queuedLowRisk();
        Files.writeString(DEMO.resolve(ReleaseManager.FAIL_NEXT_DEPLOY), "");
        Files.writeString(DEMO.resolve(ReleaseManager.FAIL_NEXT_RESTORE), "");
        manager.tick();

        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.ROLLED_BACK);
        assertThat(events.forCycle(id).getLast()).satisfies(e -> {
            assertThat(e.kind()).isEqualTo(Kind.ROLLBACK_UNVERIFIED);
            assertThat(e.detail()).contains("fail-next-restore");
        });
        assertThat(control.state().paused()).isTrue();
        assertThat(control.state().changedBy()).isEqualTo(SYSTEM);
        assertThat(cycles.history(id).getFirst().note()).contains("Rollback not verified", "Deployment is paused");
        assertThat(notifications.forCycle(id)).extracting(Notifications.Notification::subject)
                .containsOnly("ACTION NEEDED: rollback not verified: CORAL cycle #" + id);
        assertThat(notifications.forCycle(id).getFirst().body()).contains("Automatic deployment is paused");
    }

    @Test
    void aRestoreThatNeverAnswersWithTheSavedVersionIsUnverifiedAtTheTimeLimit() {
        long id = queuedLowRisk();
        manager.tick();
        manager.tick();
        bank.startsAsOtherVersion = true;
        clock.advance(Duration.ofSeconds(10));
        health.record(clock.instant(), false, "no reply (connection refused)");
        manager.tick();
        observeHealthy(4);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.OBSERVING);
        clock.advance(Duration.ofMinutes(5));
        manager.tick();
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.ROLLED_BACK);
        assertThat(events.forCycle(id).getLast().kind()).isEqualTo(Kind.ROLLBACK_UNVERIFIED);
        assertThat(events.forCycle(id).getLast().detail()).contains("/version is src-ffffffffffff (expected");
        assertThat(control.isPaused()).isTrue();
    }

    // ---- Restarts (D-02) --------------------------------------------------------------------------------------

    @Test
    void aRestartDuringDeploymentRollsBack() {
        String before = bank.runningVersion();
        long id = queuedLowRisk();
        bank.crash = null;
        manager.tick();
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.DEPLOYING);

        manager.recover(); // what the first pass after a restart does
        assertThat(events.forCycle(id)).extracting(DeploymentEvent::kind).endsWith(Kind.DEPLOY_FAILED, Kind.ROLLBACK_STARTED);
        assertThat(events.forCycle(id).getLast().detail()).isEqualTo("CORAL restarted during the deployment (D-02)");
        assertThat(bank.runningVersion()).isEqualTo(before);
        observeHealthy(3);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.ROLLED_BACK);
    }

    @Test
    void aRestartDuringObservationStartsThePeriodAgain() {
        long id = queuedLowRisk();
        manager.tick();
        manager.tick();
        observeHealthy(9);
        manager.recover();
        assertThat(windows.forCycle(id)).hasSize(2);
        observeHealthy(6);
        assertThat(lifecycle.get(id).status()).as("the original period has passed, the new one has not").isEqualTo(CycleStatus.OBSERVING);
        observeHealthy(6);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.HEALED);
        assertThat(audit.forCycle(id)).extracting(AuditLog.Event::action).contains("OBSERVATION_RESTARTED");
    }

    @Test
    void aQueuedDeploymentInterruptedBeforeTheBankChangedKeepsItsPlace() {
        long id = queuedLowRisk();
        WorkQueue.WorkItem item = work.pendingFor(id).orElseThrow();
        work.claim(item.id());
        manager.recover();
        assertThat(work.find(item.id()).orElseThrow().state()).isEqualTo("PENDING");
        assertThat(work.deploymentQueue()).extracting(WorkQueue.WorkItem::id).contains(item.id());
        assertThat(lifecycle.get(id).failedAttempts()).isZero();
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    /** Passes of the release loop, each after one healthy check 10 s later. */
    private void observeHealthy(int checks) {
        for (int i = 0; i < checks; i++) {
            clock.advance(Duration.ofSeconds(10));
            health.record(clock.instant(), true, "OK (200, status UP)");
            manager.tick();
        }
    }

    private void healNext(long id) {
        manager.tick();
        manager.tick();
        observeHealthy(12);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.HEALED);
    }

    private long queuedLowRisk() {
        long id = fixtures.s1Cycle(clock.instant());
        model.then(RepairFixtures.S1_DIAGNOSIS, RepairFixtures.S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.candidatePasses());
        fixtures.drive(id);
        assertThat(work.pendingFor(id)).get().extracting(WorkQueue.WorkItem::kind).isEqualTo(WorkKind.DEPLOY);
        return id;
    }

    private long awaitingHighRisk() {
        long id = fixtures.unmatchedCycle(clock.instant());
        model.then(RepairFixtures.S3_DIAGNOSIS, RepairFixtures.S3_FIX);
        validator.then(FakeValidator.suitePasses(false), FakeValidator.suitePasses(true));
        fixtures.drive(id);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.AWAITING_APPROVAL);
        return id;
    }
}
