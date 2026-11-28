package coral.worker;

import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.audit.AuditLog;
import coral.auth.OperatorService;
import coral.deployment.DeploymentControl;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.lifecycle.RiskLevel;
import coral.repair.Patches;
import coral.worker.WorkQueue.WorkItem;

/** Pending work is stored, survives a restart, and an interrupted repair stage is one failed attempt (D-02). */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class RepairWorkerTest {

    private static final String DB = TestDatabase.freshUrl("worker");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired WorkQueue queue;
    @Autowired LifecycleService lifecycle;
    @Autowired RepairCycleRepository cycles;
    @Autowired DeploymentControl deployment;
    @Autowired Patches patches;
    @Autowired AuditLog audit;
    @Autowired coral.sandbox.ValidationRuns runs;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    @Autowired coral.config.CoralProperties properties;

    @BeforeAll
    static void operator(@Autowired OperatorService operators) {
        operators.create("ops.worker", "correct horse battery", SYSTEM);
    }

    @AfterEach
    void cleanUp() {
        deployment.resume("ops.worker");
        for (RepairCycle c : cycles.withStatus(List.of(CycleStatus.DEPLOYING, CycleStatus.OBSERVING))) {
            lifecycle.transition(c.id(), null, CycleStatus.ROLLED_BACK, SYSTEM, "test cleanup");
        }
        for (RepairCycle c : cycles.withStatus(List.of(CycleStatus.DETECTED, CycleStatus.LOCALIZED, CycleStatus.REPAIRING,
                CycleStatus.VALIDATING, CycleStatus.AWAITING_APPROVAL))) {
            lifecycle.transition(c.id(), null, CycleStatus.UNRESOLVED, SYSTEM, "test cleanup");
        }
    }

    @Test
    void eachStatusChangeQueuesTheNextJobInTheSameTransaction() {
        RepairCycle cycle = open();
        assertThat(queue.pendingFor(cycle.id())).get().extracting(WorkItem::kind).isEqualTo(WorkKind.ANALYZE);
        lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause");
        assertThat(queue.pendingFor(cycle.id())).get().extracting(WorkItem::kind).isEqualTo(WorkKind.BASELINE);
        lifecycle.transition(cycle.id(), CycleStatus.LOCALIZED, CycleStatus.UNRESOLVED, SYSTEM, "baseline failed");
        assertThat(queue.pendingFor(cycle.id())).as("final cycles have no pending work").isEmpty();
    }

    @Test
    void theWorkerOnlyRunsJobsItHasAHandlerFor() {
        RepairCycle cycle = open();
        List<Long> handled = new ArrayList<>();
        RepairWorker worker = worker(handler(WorkKind.BASELINE, handled));
        assertThat(worker.runOnce()).as("no ANALYZE handler yet").isFalse();
        assertThat(queue.pendingFor(cycle.id())).get().extracting(WorkItem::kind).isEqualTo(WorkKind.ANALYZE);

        RepairWorker analyzing = worker(new StageHandler() {
            public WorkKind kind() { return WorkKind.ANALYZE; }
            public void handle(WorkItem item) {
                lifecycle.transition(item.cycleId(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause saved");
            }
        });
        assertThat(analyzing.runOnce()).isTrue();
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.LOCALIZED);
        assertThat(queue.pendingFor(cycle.id())).get().extracting(WorkItem::kind).isEqualTo(WorkKind.BASELINE);
    }

    @Test
    void aStageThatIsNotReadyLeavesItsJobsQueued() {
        RepairCycle cycle = open();
        boolean[] ready = {false};
        List<Long> handled = new ArrayList<>();
        RepairWorker worker = worker(new StageHandler() {
            public WorkKind kind() { return WorkKind.ANALYZE; }
            public void handle(WorkItem item) { handled.add(item.cycleId()); }
            public boolean ready() { return ready[0]; }
        });
        assertThat(worker.runOnce()).as("Gemini not configured: the job waits").isFalse();
        assertThat(queue.pendingFor(cycle.id())).get().extracting(WorkItem::kind).isEqualTo(WorkKind.ANALYZE);
        ready[0] = true;
        assertThat(worker.runOnce()).isTrue();
        assertThat(handled).hasSize(1);
    }

    @Test
    void aRepairStageInterruptedByARestartConsumesExactlyOneFailedAttemptAcrossTwoRestarts() {
        RepairCycle cycle = open();
        lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause");
        WorkItem first = queue.pendingFor(cycle.id()).orElseThrow();
        assertThat(queue.claim(first.id())).isTrue(); // the JVM stops while the baseline runs

        assertThat(worker().recover()).as("first restart").isEqualTo(1);
        assertThat(queue.find(first.id()).orElseThrow().state()).isEqualTo("FAILED");
        assertThat(lifecycle.get(cycle.id()).failedAttempts()).isEqualTo(1);
        WorkItem second = queue.pendingFor(cycle.id()).orElseThrow();
        assertThat(second.kind()).as("the stage is tried again").isEqualTo(WorkKind.BASELINE);
        assertThat(worker().recover()).as("recovering twice counts nothing more").isZero();
        assertThat(lifecycle.get(cycle.id()).failedAttempts()).isEqualTo(1);

        assertThat(queue.claim(second.id())).isTrue(); // and stops again during the retry
        assertThat(worker().recover()).as("second restart").isEqualTo(1);
        RepairCycle after = lifecycle.get(cycle.id());
        assertThat(after.failedAttempts()).isEqualTo(2);
        assertThat(after.status()).as("still within the limit of " + properties.attemptLimit()).isEqualTo(CycleStatus.LOCALIZED);
        assertThat(audit.forCycle(cycle.id())).filteredOn(e -> e.action().equals("ATTEMPT_FAILED")).extracting(AuditLog.Event::detail)
                .containsExactly("Failed attempt 1 of 3: the baseline stage was interrupted by a CORAL restart",
                        "Failed attempt 2 of 3: the baseline stage was interrupted by a CORAL restart");

        queue.claim(queue.pendingFor(cycle.id()).orElseThrow().id());
        worker().recover(); // a third restart reaches the limit
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(cycles.history(cycle.id()).getFirst().note()).startsWith("Attempt limit reached (3 of 3)");
    }

    @Test
    void anInterruptedValidationGoesBackToRepairingButAFinishedOneIsNotCounted() {
        RepairCycle cycle = open();
        lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause");
        lifecycle.transition(cycle.id(), CycleStatus.LOCALIZED, CycleStatus.REPAIRING, SYSTEM, "baseline");
        patches.save(cycle.id(), 1, "src-0123456789ab", List.of("src/main/java/bank/admin/A.java"), "+x", null);
        lifecycle.transition(cycle.id(), CycleStatus.REPAIRING, CycleStatus.VALIDATING, SYSTEM, "attempt 1");
        queue.claim(queue.pendingFor(cycle.id()).orElseThrow().id());

        worker().recover();
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(CycleStatus.REPAIRING);
        assertThat(lifecycle.get(cycle.id()).failedAttempts()).isEqualTo(1);
    }

    @Test
    void aJobWhoseStageAlreadyFinishedIsNotRepeatedAfterARestart() {
        RepairCycle cycle = open();
        WorkItem analyze = queue.pendingFor(cycle.id()).orElseThrow();
        queue.claim(analyze.id());
        lifecycle.transition(cycle.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "done just before the stop");

        worker().recover();
        assertThat(queue.find(analyze.id()).orElseThrow().state()).isEqualTo("CANCELLED");
        assertThat(queue.pendingFor(cycle.id())).get().extracting(WorkItem::kind).isEqualTo(WorkKind.BASELINE);
    }

    @Test
    void theRepairWorkerLeavesDeploymentJobsToTheReleaseManager() {
        RepairCycle cycle = queuedLowRisk();
        List<Long> handled = new ArrayList<>();
        RepairWorker worker = worker(handler(WorkKind.DEPLOY, handled));
        assertThat(worker.handledKinds()).doesNotContain(WorkKind.DEPLOY);
        assertThat(worker.runOnce()).isFalse();
        assertThat(queue.deploymentQueue()).extracting(WorkItem::cycleId).contains(cycle.id());
    }

    @Test
    void aFailingJobIsRecordedAndDoesNotStopTheWorker() {
        RepairCycle cycle = open();
        RepairWorker worker = worker(new StageHandler() {
            public WorkKind kind() { return WorkKind.ANALYZE; }
            public void handle(WorkItem item) { throw new IllegalStateException("Gemini unavailable"); }
        });
        assertThat(worker.runOnce()).isTrue();
        assertThat(audit.forCycle(cycle.id())).extracting(AuditLog.Event::detail).anyMatch(d -> d.contains("Gemini unavailable"));
    }

    private RepairCycle open() {
        return lifecycle.open("UNMATCHED", "Worker.test() throws", "worker " + TestDatabase.uniqueTag());
    }

    private RepairCycle queuedLowRisk() {
        RepairCycle c = open();
        lifecycle.transition(c.id(), CycleStatus.DETECTED, CycleStatus.LOCALIZED, SYSTEM, "root cause");
        lifecycle.transition(c.id(), CycleStatus.LOCALIZED, CycleStatus.REPAIRING, SYSTEM, "baseline");
        lifecycle.transition(c.id(), CycleStatus.REPAIRING, CycleStatus.VALIDATING, SYSTEM, "attempt 1");
        long patch = patches.save(c.id(), 1, "a1b2c3d", List.of("bank/src/main/java/com/bank/A.java"), "+x", null);
        return lifecycle.acceptValidatedPatch(c.id(), patch, RiskLevel.LOW);
    }

    private RepairWorker worker(StageHandler... handlers) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        for (int i = 0; i < handlers.length; i++) {
            beans.addBean("handler" + i, handlers[i]);
        }
        return new RepairWorker(queue, beans.getBeanProvider(StageHandler.class), cycles, lifecycle, patches, runs, audit, tx);
    }

    private static StageHandler handler(WorkKind kind, List<Long> seen) {
        return new StageHandler() {
            public WorkKind kind() { return kind; }
            public void handle(WorkItem item) { seen.add(item.cycleId()); }
        };
    }
}
