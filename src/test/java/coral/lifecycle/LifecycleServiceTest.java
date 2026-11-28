package coral.lifecycle;

import static coral.lifecycle.CycleStatus.AWAITING_APPROVAL;
import static coral.lifecycle.CycleStatus.DEPLOYING;
import static coral.lifecycle.CycleStatus.DETECTED;
import static coral.lifecycle.CycleStatus.HEALED;
import static coral.lifecycle.CycleStatus.LOCALIZED;
import static coral.lifecycle.CycleStatus.OBSERVING;
import static coral.lifecycle.CycleStatus.REPAIRING;
import static coral.lifecycle.CycleStatus.ROLLED_BACK;
import static coral.lifecycle.CycleStatus.UNRESOLVED;
import static coral.lifecycle.CycleStatus.VALIDATING;
import static coral.lifecycle.LifecycleService.SYSTEM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.auth.OperatorService;
import coral.deployment.DeploymentControl;
import coral.lifecycle.LifecycleException.IllegalTransition;
import coral.lifecycle.LifecycleException.Refused;
import coral.lifecycle.LifecycleException.StaleCycle;
import coral.lifecycle.LifecycleException.TerminalCycle;
import coral.lifecycle.PatchReviewRepository.Decision;
import coral.repair.Patches;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;

@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
@ExtendWith(OutputCaptureExtension.class)
class LifecycleServiceTest {

    private static final String DB = TestDatabase.freshUrl("lifecycle");
    private static final String OPERATOR = "ops.reviewer";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired LifecycleService lifecycle;
    @Autowired RepairCycleRepository cycles;
    @Autowired PatchReviewRepository reviews;
    @Autowired Patches patches;
    @Autowired WorkQueue work;
    @Autowired DeploymentControl deployment;
    @Autowired JdbcTemplate jdbc;

    @BeforeAll
    static void operator(@Autowired OperatorService operators, @Autowired coral.auth.OperatorRepository repo) {
        if (!repo.exists(OPERATOR)) {
            operators.create(OPERATOR, "correct horse battery", SYSTEM);
        }
    }

    /** Leaves no deployment running or paused, so every test starts from the same deployment state. */
    @AfterEach
    void finishDeployments() {
        deployment.resume(OPERATOR);
        for (RepairCycle c : cycles.withStatus(List.of(DEPLOYING, OBSERVING))) {
            lifecycle.transition(c.id(), null, ROLLED_BACK, SYSTEM, "test cleanup");
        }
    }

    @Test
    void openingTheSameProblemTwiceKeepsOneUnfinishedCycle() {
        RepairCycle first = lifecycle.open("STATEMENT_MONTH_ROLLOVER", "StatementService.periodEnd() throws", "Invalid value 13 for account 1001");
        RepairCycle again = lifecycle.open("STATEMENT_MONTH_ROLLOVER", "StatementService.periodEnd() throws", "Invalid value 13 for account 2002");
        assertThat(again.id()).isEqualTo(first.id());
        assertThat(first.status()).isEqualTo(DETECTED);
        assertThat(cycles.history(first.id())).singleElement().satisfies(c -> {
            assertThat(c.fromStatus()).isNull();
            assertThat(c.toStatus()).isEqualTo(DETECTED);
            assertThat(c.changedBy()).isEqualTo(SYSTEM);
        });
        assertThat(work.pendingFor(first.id())).get().extracting(WorkQueue.WorkItem::kind).isEqualTo(WorkKind.ANALYZE);
    }

    @Test
    void lowRiskPatchSkipsApprovalAndHeals() {
        RepairCycle cycle = validating();
        long patch = savePatch(cycle);
        RepairCycle accepted = lifecycle.acceptValidatedPatch(cycle.id(), patch, RiskLevel.LOW);
        assertThat(accepted.status()).as("queued Low-risk patch keeps its status (D-05)").isEqualTo(VALIDATING);
        assertThat(work.pendingFor(cycle.id())).get().extracting(WorkQueue.WorkItem::kind).isEqualTo(WorkKind.DEPLOY);

        assertThat(lifecycle.startDeployment(cycle.id()).status()).isEqualTo(DEPLOYING);
        lifecycle.transition(cycle.id(), DEPLOYING, OBSERVING, SYSTEM, "new version healthy");
        RepairCycle healed = lifecycle.transition(cycle.id(), OBSERVING, HEALED, SYSTEM, "observation period clean");

        assertThat(healed.status()).isEqualTo(HEALED);
        List<StatusChange> history = cycles.history(cycle.id());
        assertThat(history).extracting(StatusChange::toStatus)
                .containsExactly(HEALED, OBSERVING, DEPLOYING, VALIDATING, REPAIRING, LOCALIZED, DETECTED)
                .doesNotContain(AWAITING_APPROVAL);
        assertThat(history).allSatisfy(c -> {
            assertThat(c.changedBy()).isEqualTo(SYSTEM);
            assertThat(c.changedAt()).isNotNull();
        });
        assertThat(work.pendingFor(cycle.id())).isEmpty();
    }

    @Test
    void mediumRiskWaitsForApprovalWhichIsStoredApartFromTheStatus() {
        RepairCycle cycle = validating();
        long patch = savePatch(cycle);
        assertThat(lifecycle.acceptValidatedPatch(cycle.id(), patch, RiskLevel.MEDIUM).status()).isEqualTo(AWAITING_APPROVAL);
        assertThat(work.pendingFor(cycle.id())).isEmpty();

        lifecycle.approve(cycle.id(), OPERATOR);
        assertThat(lifecycle.get(cycle.id()).status()).as("approval alone does not change the status").isEqualTo(AWAITING_APPROVAL);
        assertThat(reviews.forPatch(patch)).get().satisfies(r -> {
            assertThat(r.decision()).isEqualTo(Decision.APPROVED);
            assertThat(r.reviewedBy()).isEqualTo(OPERATOR);
            assertThat(r.reviewedAt()).isNotNull();
        });
        assertThat(work.deploymentQueue()).extracting(WorkQueue.WorkItem::cycleId).contains(cycle.id());
        int queued = work.deploymentQueue().size();
        assertThat(lifecycle.approve(cycle.id(), patch, OPERATOR).recorded()).as("a second click changes nothing").isFalse();
        assertThat(work.deploymentQueue()).hasSize(queued);
        assertThat(reviews.forCycle(cycle.id())).hasSize(1);

        lifecycle.startDeployment(cycle.id());
        assertThat(cycles.history(cycle.id()).get(0)).satisfies(c -> {
            assertThat(c.toStatus()).isEqualTo(DEPLOYING);
            assertThat(c.changedBy()).as("recorded under the approving operator (D-06)").isEqualTo(OPERATOR);
        });
    }

    @Test
    void approvalIsRequiredBeforeAMediumOrHighRiskDeployment() {
        RepairCycle cycle = awaitingApproval(RiskLevel.HIGH);
        assertThatThrownBy(() -> lifecycle.startDeployment(cycle.id())).isInstanceOf(Refused.class).hasMessageContaining("not been approved");
        assertThatThrownBy(() -> lifecycle.transition(cycle.id(), AWAITING_APPROVAL, DEPLOYING, SYSTEM, "skip"))
                .isInstanceOf(Refused.class);
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(AWAITING_APPROVAL);
    }

    @Test
    void rejectionNeedsAReasonAndEndsTheCycleUnderTheOperatorsName() {
        RepairCycle cycle = awaitingApproval(RiskLevel.HIGH);
        int before = cycles.history(cycle.id()).size();
        assertThatThrownBy(() -> lifecycle.reject(cycle.id(), OPERATOR, "   ")).isInstanceOf(Refused.class).hasMessageContaining("reason is required");
        assertThat(cycles.history(cycle.id())).hasSize(before);

        RepairCycle rejected = lifecycle.reject(cycle.id(), OPERATOR, "Rounding rule needs a product decision");
        assertThat(rejected.status()).isEqualTo(UNRESOLVED);
        assertThat(cycles.history(cycle.id()).get(0)).satisfies(c -> {
            assertThat(c.fromStatus()).isEqualTo(AWAITING_APPROVAL);
            assertThat(c.changedBy()).isEqualTo(OPERATOR);
            assertThat(c.note()).contains("Rounding rule needs a product decision");
        });
        assertThat(reviews.forCycle(cycle.id())).singleElement().satisfies(r -> {
            assertThat(r.decision()).isEqualTo(Decision.REJECTED);
            assertThat(r.reason()).isEqualTo("Rounding rule needs a product decision");
        });
    }

    @Test
    void failedValidationRetriesUntilTheAttemptLimit() {
        RepairCycle cycle = validating();
        assertThat(lifecycle.recordFailedAttempt(cycle.id(), "1 regression test failed").status()).isEqualTo(REPAIRING);
        lifecycle.transition(cycle.id(), REPAIRING, VALIDATING, SYSTEM, "attempt 2");
        assertThat(lifecycle.recordFailedAttempt(cycle.id(), "build failed").status()).isEqualTo(REPAIRING);
        lifecycle.transition(cycle.id(), REPAIRING, VALIDATING, SYSTEM, "attempt 3");

        RepairCycle last = lifecycle.recordFailedAttempt(cycle.id(), "tests failed");
        assertThat(last.status()).isEqualTo(UNRESOLVED);
        assertThat(last.failedAttempts()).isEqualTo(3);
        assertThat(cycles.history(cycle.id()).get(0).note()).startsWith("Attempt limit reached (3 of 3)");
        assertThat(work.pendingFor(cycle.id())).isEmpty();
    }

    @Test
    void deploymentAndObservationCanRollBack() {
        RepairCycle deploying = deploying();
        assertThat(lifecycle.transition(deploying.id(), DEPLOYING, ROLLED_BACK, SYSTEM, "deployment failed").status()).isEqualTo(ROLLED_BACK);

        RepairCycle observing = deploying();
        lifecycle.transition(observing.id(), DEPLOYING, OBSERVING, SYSTEM, "healthy");
        assertThat(lifecycle.transition(observing.id(), OBSERVING, ROLLED_BACK, SYSTEM, "health check failed").status()).isEqualTo(ROLLED_BACK);
    }

    @Test
    void illegalChangesAreRejectedAndNothingIsWritten(CapturedOutput output) {
        RepairCycle detected = lifecycle.open("UNMATCHED", "X.y() throws", "illegal " + TestDatabase.uniqueTag());
        assertRejectedWithoutWriting(detected, VALIDATING);
        assertRejectedWithoutWriting(detected, HEALED);
        RepairCycle validating = validating();
        assertRejectedWithoutWriting(validating, AWAITING_APPROVAL); // no risk yet
        assertRejectedWithoutWriting(validating, OBSERVING);
        RepairCycle awaiting = awaitingApproval(RiskLevel.MEDIUM);
        assertRejectedWithoutWriting(awaiting, REPAIRING);
        assertRejectedWithoutWriting(awaiting, VALIDATING);
        assertThat(output).contains("Refused status change: Illegal status change DETECTED -> VALIDATING");
    }

    @Test
    void finalCyclesCannotChangeInTheServiceOrTheDatabase() {
        RepairCycle healed = deploying();
        lifecycle.transition(healed.id(), DEPLOYING, OBSERVING, SYSTEM, "healthy");
        lifecycle.transition(healed.id(), OBSERVING, HEALED, SYSTEM, "clean");
        RepairCycle unresolved = lifecycle.transition(validating().id(), VALIDATING, UNRESOLVED, SYSTEM, "baseline failed");
        RepairCycle rolledBack = lifecycle.transition(deploying().id(), DEPLOYING, ROLLED_BACK, SYSTEM, "deploy failed");

        for (RepairCycle c : List.of(lifecycle.get(healed.id()), unresolved, rolledBack)) {
            int before = cycles.history(c.id()).size();
            for (CycleStatus target : CycleStatus.values()) {
                assertThatThrownBy(() -> lifecycle.transition(c.id(), null, target, SYSTEM, "try"))
                        .as(c.status() + " -> " + target).isInstanceOf(TerminalCycle.class);
            }
            assertThatThrownBy(() -> lifecycle.recordFailedAttempt(c.id(), "late")).isInstanceOf(TerminalCycle.class);
            assertThatThrownBy(() -> lifecycle.approve(c.id(), OPERATOR)).isInstanceOf(TerminalCycle.class);
            assertThatThrownBy(() -> lifecycle.reject(c.id(), OPERATOR, "late")).isInstanceOf(TerminalCycle.class);
            assertThatThrownBy(() -> jdbc.update("UPDATE repair_cycle SET status = 'DETECTED' WHERE id = ?", c.id()))
                    .isInstanceOf(DataAccessException.class).hasMessageContaining("final status cannot change");
            assertThat(cycles.history(c.id())).hasSize(before);
            assertThat(lifecycle.get(c.id()).status()).isEqualTo(c.status());
        }
    }

    @Test
    void aStaleViewIsRejected() {
        RepairCycle cycle = lifecycle.open("UNMATCHED", "X.y() throws", "stale " + TestDatabase.uniqueTag());
        assertThatThrownBy(() -> lifecycle.transition(cycle.id(), LOCALIZED, REPAIRING, SYSTEM, "late"))
                .isInstanceOf(StaleCycle.class);
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(DETECTED);
    }

    @Test
    void statusChangeAndItsAuditRecordAreSavedTogetherOrNotAtAll() {
        RepairCycle cycle = lifecycle.open("UNMATCHED", "X.y() throws", "atomic " + TestDatabase.uniqueTag());
        jdbc.execute("CREATE TEMP TRIGGER fail_audit BEFORE INSERT ON status_change WHEN NEW.note = 'fail-for-test' "
                + "BEGIN SELECT RAISE(ABORT, 'forced audit failure'); END");
        try {
            assertThatThrownBy(() -> lifecycle.transition(cycle.id(), DETECTED, LOCALIZED, SYSTEM, "fail-for-test"))
                    .isInstanceOf(DataAccessException.class);
        } finally {
            jdbc.execute("DROP TRIGGER fail_audit");
        }
        RepairCycle after = lifecycle.get(cycle.id());
        assertThat(after.status()).as("status update rolled back with the failed audit insert").isEqualTo(DETECTED);
        assertThat(after.version()).isEqualTo(cycle.version());
        assertThat(cycles.history(cycle.id())).hasSize(1);
        assertThat(work.pendingFor(cycle.id())).get().extracting(WorkQueue.WorkItem::kind).isEqualTo(WorkKind.ANALYZE);
    }

    @Test
    void onlySystemOrAKnownOperatorCanChangeAStatus() {
        RepairCycle cycle = lifecycle.open("UNMATCHED", "X.y() throws", "actor " + TestDatabase.uniqueTag());
        assertThatThrownBy(() -> lifecycle.transition(cycle.id(), DETECTED, LOCALIZED, "mallory", "x"))
                .isInstanceOf(Refused.class).hasMessageContaining("Unknown operator");
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(DETECTED);
    }

    @Test
    void pausedDeploymentKeepsTheQueueAndOneDeploymentRunsAtATime() {
        RepairCycle first = validatingWithLowRiskPatch();
        RepairCycle second = validatingWithLowRiskPatch();

        deployment.pause(OPERATOR);
        assertThatThrownBy(() -> lifecycle.startDeployment(first.id())).isInstanceOf(Refused.class).hasMessageContaining("paused");
        assertThat(lifecycle.get(first.id()).status()).isEqualTo(VALIDATING);
        deployment.resume(OPERATOR);

        lifecycle.startDeployment(first.id());
        assertThatThrownBy(() -> lifecycle.startDeployment(second.id())).isInstanceOf(Refused.class).hasMessageContaining("Another patch");
        assertThat(work.pendingFor(second.id())).get().extracting(WorkQueue.WorkItem::kind).isEqualTo(WorkKind.DEPLOY);
    }

    // ----- helpers that drive a cycle along legal paths -----

    private void assertRejectedWithoutWriting(RepairCycle cycle, CycleStatus target) {
        int before = cycles.history(cycle.id()).size();
        assertThatThrownBy(() -> lifecycle.transition(cycle.id(), cycle.status(), target, SYSTEM, "illegal"))
                .as(cycle.status() + " -> " + target).isInstanceOf(IllegalTransition.class);
        assertThat(lifecycle.get(cycle.id()).status()).isEqualTo(cycle.status());
        assertThat(cycles.history(cycle.id())).hasSize(before);
    }

    private RepairCycle validating() {
        RepairCycle c = lifecycle.open("TRANSFER_FEE_DIVISION", "TransferService.fee() throws ArithmeticException",
                "Non-terminating decimal expansion " + TestDatabase.uniqueTag());
        lifecycle.transition(c.id(), DETECTED, LOCALIZED, SYSTEM, "root cause saved");
        lifecycle.transition(c.id(), LOCALIZED, REPAIRING, SYSTEM, "baseline passed");
        return lifecycle.transition(c.id(), REPAIRING, VALIDATING, SYSTEM, "attempt 1");
    }

    private long savePatch(RepairCycle cycle) {
        int attempt = lifecycle.get(cycle.id()).failedAttempts() + 1;
        return patches.save(cycle.id(), attempt, "a1b2c3d", List.of("bank/src/main/java/com/bank/transfer/TransferService.java"),
                "@@ -57 +57 @@\n-return base.divide(THREE);\n+return base.divide(THREE, 2, RoundingMode.HALF_EVEN);", "Round to cents");
    }

    private RepairCycle awaitingApproval(RiskLevel risk) {
        RepairCycle c = validating();
        return lifecycle.acceptValidatedPatch(c.id(), savePatch(c), risk);
    }

    private RepairCycle validatingWithLowRiskPatch() {
        RepairCycle c = validating();
        return lifecycle.acceptValidatedPatch(c.id(), savePatch(c), RiskLevel.LOW);
    }

    private RepairCycle deploying() {
        return lifecycle.startDeployment(validatingWithLowRiskPatch().id());
    }
}
