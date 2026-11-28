package coral.repair;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.detection.BankLog;
import coral.detection.EvidenceRepository;
import coral.detection.LogEntry;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.repair.Patches.Patch;
import coral.sandbox.SandboxService;
import coral.sandbox.ValidationRuns;
import coral.sandbox.ValidationRuns.Run;
import coral.worker.WorkQueue;
import coral.worker.WorkQueue.WorkItem;

/**
 * The repair path through the real Docker validator (coral-validator:local) and the real bank source, with canned
 * Gemini answers. Needs Docker and the validator image, so it runs only with CORAL_DOCKER_TESTS=true:
 *
 *   docker compose build validator && CORAL_DOCKER_TESTS=true ./mvnw test -Dtest=RealValidatorTest
 */
@EnabledIfEnvironmentVariable(named = "CORAL_DOCKER_TESTS", matches = "true")
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false", "coral.stage-time-limit=5m"})
class RealValidatorTest {

    private static final String DB = TestDatabase.freshUrl("real-validator");

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
        registry.add("coral.sandbox.work-dir", () -> "target/test-work/real-" + System.nanoTime());
    }

    @TestConfiguration
    static class CannedGemini {
        @Bean @Primary FakeRepairModel fakeModel() {
            return new FakeRepairModel();
        }

        @Bean @Primary coral.deployment.FakeBank fakeBank() {
            return coral.deployment.FakeBank.runningSourceFolder(java.nio.file.Path.of("bank"));
        }
    }

    static final String BROKEN = RepairStagesTest.S1_FIX.replace("atDay(1);", "atDay(1)");

    @Autowired LifecycleService lifecycle;
    @Autowired EvidenceRepository evidence;
    @Autowired RepairService repair;
    @Autowired SandboxService sandbox;
    @Autowired Patches patches;
    @Autowired ValidationRuns runs;
    @Autowired WorkQueue work;
    @Autowired FakeRepairModel model;
    @Autowired coral.deployment.Releases releases;
    @Autowired coral.deployment.ReleaseStore store;
    @Autowired coral.sandbox.TargetSource source;

    @Test
    void knownFaultBaselineRejectedCandidatesAndTheFixInTheRealValidator() {
        String tag = TestDatabase.uniqueTag();
        long id = lifecycle.openOrJoin("STATEMENT_MONTH_ROLLOVER", "StatementService.periodEnd() throws DateTimeException",
                "java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13 " + tag, "test").cycle().id();
        evidence.insert("real:" + tag, "bank.log", new LogEntry(Instant.now(), "ERROR", BankLog.TOMCAT, "exec-1",
                BankLog.S1_MESSAGE, BankLog.S1_TRACE), Instant.now(), "STATEMENT_MONTH_ROLLOVER", id);
        model.then(RepairStagesTest.S1_DIAGNOSIS, RepairStagesTest.POM_EDIT, BROKEN, RepairStagesTest.S1_FIX);

        drive(id);

        List<Run> all = runs.forCycle(id);
        all.forEach(r -> System.out.println("RUN " + r.kind() + " passed=" + r.passed() + " | " + r.summary()));
        assertThat(all).hasSize(4);
        assertThat(all.get(0).summary()).isEqualTo("build succeeded; regression suite 6 passed, 0 failed, 0 skipped; "
                + "StatementMonthRolloverTest: failed as expected (java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13)");
        assertThat(all.get(1).summary()).isEqualTo("protected file changed: pom.xml, src/test/java/bank/admin/StatementPeriodTest.java");
        assertThat(all.get(2).summary()).isEqualTo("build failed");
        assertThat(all.get(2).output()).contains("StatementService.java:[51,44] ';' expected");
        assertThat(all.get(3).summary()).isEqualTo("build succeeded; regression suite 6 passed, 0 failed, 0 skipped; StatementMonthRolloverTest: passed");
        Patch accepted = patches.latestFor(id).orElseThrow();
        assertThat(accepted.attemptNo()).isEqualTo(3);
        assertThat(patches.eventsFor(accepted.id())).extracting(Patches.PatchEvent::kind).containsExactly("VALIDATION_PASSED", "ACCEPTED");
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.VALIDATING);
        // Prompt 06: the real harness exported the release it built before the tests, and CORAL verified and kept it.
        coral.deployment.Releases.Release release = releases.latestValidated(accepted.id()).orElseThrow();
        assertThat(release.baseRevision()).isEqualTo(accepted.baseVersion());
        assertThat(store.has(release.jarSha256())).isTrue();
        assertThat(source.revision(release.revision()).read("src/main/java/bank/admin/StatementService.java"))
                .contains("return month.plusMonths(1).atDay(1);");
        assertThat(lifecycle.get(id).failedAttempts()).isEqualTo(2);
    }

    @Test
    void unmatchedFaultUsesTheSuiteOnlyInTheRealValidator() {
        String tag = TestDatabase.uniqueTag();
        String trace = "java.lang.IndexOutOfBoundsException: toIndex = 5\n\tat java.base/java.util.ArrayList.subList(ArrayList.java:1190)\n"
                + "\tat bank.admin.ReportService.topCustomers(ReportService.java:27)\n";
        long id = lifecycle.openOrJoin("UNMATCHED", "ReportService.topCustomers() throws IndexOutOfBoundsException",
                "java.lang.IndexOutOfBoundsException: toIndex = 5 " + tag, "test").cycle().id();
        evidence.insert("real:" + tag, "bank.log", new LogEntry(Instant.now(), "ERROR", BankLog.TOMCAT, "exec-2",
                "Servlet.service() threw exception", trace), Instant.now(), "UNMATCHED", id);
        String fix = """
                {"summary": "Take at most five customers.", "diff": "--- a/src/main/java/bank/admin/ReportService.java\\n+++ b/src/main/java/bank/admin/ReportService.java\\n@@ -26,2 +26,2 @@\\n                 \\"\\"\\").query(CustomerBalance.class).list();\\n-        return ranked.subList(0, TOP_CUSTOMERS);\\n+        return ranked.subList(0, Math.min(TOP_CUSTOMERS, ranked.size()));\\n"}""";
        model.then(RepairStagesTest.S3_DIAGNOSIS, fix);

        drive(id);

        List<Run> all = runs.forCycle(id);
        all.forEach(r -> System.out.println("RUN " + r.kind() + " passed=" + r.passed() + " | " + r.summary()));
        assertThat(all).hasSize(2).allSatisfy(r -> {
            assertThat(r.passed()).isTrue();
            assertThat(r.catalogTest()).isEqualTo("not applicable: no catalogue test for an Unmatched problem");
        });
    }

    private void drive(long cycleId) {
        for (int step = 0; step < 20; step++) {
            Optional<WorkItem> next = work.pendingFor(cycleId);
            if (next.isEmpty() || next.get().kind() == coral.worker.WorkKind.DEPLOY || !work.claim(next.get().id())) {
                return;
            }
            switch (next.get().kind()) {
                case ANALYZE -> repair.analyze(cycleId);
                case BASELINE -> sandbox.baseline(cycleId);
                case GENERATE_PATCH -> repair.generatePatch(cycleId);
                case VALIDATE -> sandbox.validate(cycleId);
                default -> {
                    return;
                }
            }
            work.finish(next.get().id());
        }
    }
}
