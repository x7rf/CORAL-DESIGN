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

/** Pending work is stored, survives a restart, and deployment jobs respect pause and one-at-a-time (FR-17). */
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
    void aJobInterruptedByARestartIsQueuedAgain() {
        RepairCycle cycle = open();
        WorkItem item = queue.pendingFor(cycle.id()).orElseThrow();
        assertThat(queue.claim(item.id())).isTrue(); // the JVM stops while this job runs

        int recovered = worker().recover(); // what happens on the next start
        assertThat(recovered).isGreaterThanOrEqualTo(1);
        WorkItem again = queue.find(item.id()).orElseThrow();
        assertThat(again.state()).isEqualTo("PENDING");
        assertThat(again.recoveries()).isEqualTo(1);
        assertThat(audit.forCycle(cycle.id())).extracting(AuditLog.Event::action).contains("WORK_RECOVERED");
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
    void deploymentJobsWaitWhilePausedAndRunOldestFirstOneAtATime() {
        RepairCycle first = queuedLowRisk();
        RepairCycle second = queuedLowRisk();
        List<Long> deployed = new ArrayList<>();
        RepairWorker worker = worker(new StageHandler() {
            public WorkKind kind() { return WorkKind.DEPLOY; }
            public void handle(WorkItem item) {
                lifecycle.startDeployment(item.cycleId());
                deployed.add(item.cycleId());
            }
        });

        deployment.pause("ops.worker");
        assertThat(worker.runOnce()).as("paused: nothing deploys").isFalse();
        assertThat(queue.deploymentQueue()).extracting(WorkItem::cycleId).containsSubsequence(first.id(), second.id());

        deployment.resume("ops.worker");
        assertThat(worker.runOnce()).isTrue();
        assertThat(worker.runOnce()).as("one deployment at a time").isFalse();
        assertThat(deployed).containsExactly(first.id());
        assertThat(lifecycle.get(second.id()).status()).isEqualTo(CycleStatus.VALIDATING);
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
        return new RepairWorker(queue, beans.getBeanProvider(StageHandler.class), deployment, cycles, audit);
    }

    private static StageHandler handler(WorkKind kind, List<Long> seen) {
        return new StageHandler() {
            public WorkKind kind() { return kind; }
            public void handle(WorkItem item) { seen.add(item.cycleId()); }
        };
    }
}
