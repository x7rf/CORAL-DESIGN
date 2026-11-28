package coral.repair;

import java.nio.file.Path;
import coral.deployment.FakeBank;
import coral.deployment.ReleaseStore;
import coral.deployment.Releases;
import coral.lifecycle.RiskLevel;
import coral.sandbox.BaselineTests;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.audit.AuditLog;
import coral.detection.BankLog;
import coral.detection.EvidenceRepository;
import coral.detection.LogEntry;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.repair.Diagnoses.Diagnosis;
import coral.repair.Patches.Patch;
import coral.sandbox.SandboxService;
import coral.sandbox.TargetSource;
import coral.sandbox.ValidationRuns;
import coral.sandbox.ValidationRuns.Run;
import coral.worker.RepairWorker;
import coral.worker.StageFailure;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;
import coral.worker.WorkQueue.WorkItem;

/**
 * Prompt 05's repair path end to end, deterministically: a canned Gemini (H1) and a scripted validator, with the real
 * stages, verdict rules, lifecycle service, records and the real bank source as the target revision.
 */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class RepairStagesTest {

    private static final String DB = TestDatabase.freshUrl("repair");
    private static final String S1 = "STATEMENT_MONTH_ROLLOVER";
    private static final String S1_EXCEPTION = "java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13";

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
        registry.add("coral.sandbox.work-dir", () -> "target/test-work/repair-" + System.nanoTime());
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
    }

    static final String S1_DIAGNOSIS = """
            {"faultyClass": "bank.admin.StatementService", "faultyMethod": "periodEnd",
             "cause": "For December, month + 1 is 13, and LocalDate.of rejects month 13.",
             "logQuote": "Invalid value for MonthOfYear (valid values 1 - 12): 13",
             "stackFrame": "at bank.admin.StatementService.periodEnd(StatementService.java:51)",
             "sourceFile": "src/main/java/bank/admin/StatementService.java", "sourceStartLine": 50, "sourceEndLine": 52}""";

    static final String S3_DIAGNOSIS = """
            {"faultyClass": "bank.admin.ReportService", "faultyMethod": "topCustomers",
             "cause": "subList(0, 5) fails when fewer than five customers exist.",
             "logQuote": "IndexOutOfBoundsException: toIndex = 5",
             "stackFrame": "bank.admin.ReportService.topCustomers(ReportService.java:27)",
             "sourceFile": "src/main/java/bank/admin/ReportService.java", "sourceStartLine": 27, "sourceEndLine": 27}""";

    static final String S1_FIX = """
            {"summary": "Compute the end of the period with YearMonth so December rolls over to January.",
             "diff": "--- a/src/main/java/bank/admin/StatementService.java\\n+++ b/src/main/java/bank/admin/StatementService.java\\n@@ -50,3 +50,3 @@\\n     static LocalDate periodEnd(YearMonth month) {\\n-        return LocalDate.of(month.getYear(), month.getMonthValue() + 1, 1);\\n+        return month.plusMonths(1).atDay(1);\\n     }\\n"}""";

    static final String POM_EDIT = """
            {"summary": "Change the build.",
             "diff": "--- a/pom.xml\\n+++ b/pom.xml\\n@@ -1,1 +1,2 @@\\n <?xml version=\\"1.0\\" encoding=\\"UTF-8\\"?>\\n+<!-- x -->\\n--- a/src/test/java/bank/admin/StatementPeriodTest.java\\n+++ b/src/test/java/bank/admin/StatementPeriodTest.java\\n@@ -1,1 +1,1 @@\\n-package bank.admin;\\n+package bank.admin; \\n"}""";

    @Autowired LifecycleService lifecycle;
    @Autowired EvidenceRepository evidence;
    @Autowired RepairService repair;
    @Autowired SandboxService sandbox;
    @Autowired Diagnoses diagnoses;
    @Autowired Patches patches;
    @Autowired ValidationRuns runs;
    @Autowired WorkQueue work;
    @Autowired AuditLog audit;
    @Autowired RepairWorker worker;
    @Autowired FakeRepairModel model;
    @Autowired FakeValidator validator;
    @Autowired TargetSource source;
    @Autowired RepairCycleRepository cycles;
    @Autowired BaselineTests baselineTests;
    @Autowired Releases releases;
    @Autowired ReleaseStore store;

    @BeforeEach
    void reset() {
        model.reset();
        validator.reset();
    }

    @Test
    void knownFaultIsDiagnosedBaselinedPatchedAndValidated() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.candidatePasses());

        drive(id);

        // Diagnosis: saved with its checked references, before the change to Localized.
        Diagnosis d = diagnoses.latestFor(id).orElseThrow();
        assertThat(d.location()).isEqualTo("StatementService.periodEnd");
        assertThat(d.revision()).matches("src-[0-9a-f]{12}");
        assertThat(d.sourceExcerpt()).contains("51:         return LocalDate.of(month.getYear(), month.getMonthValue() + 1, 1);");
        assertThat(d.logQuote()).isEqualTo("Invalid value for MonthOfYear (valid values 1 - 12): 13");
        assertThat(d.stackFrame()).isEqualTo("bank.admin.StatementService.periodEnd(StatementService.java:51)");
        var history = lifecycle.get(id);
        assertThat(history.status()).isEqualTo(CycleStatus.VALIDATING);
        assertThat(history.failedAttempts()).isZero();

        // Baseline: suite passes, catalogue test fails for the expected reason.
        List<Run> all = runs.forCycle(id);
        assertThat(all).hasSize(2);
        Run baseline = all.getFirst();
        assertThat(baseline.kind()).isEqualTo("BASELINE");
        assertThat(baseline.passed()).isTrue();
        assertThat(baseline.revision()).isEqualTo(d.revision());
        assertThat(baseline.regression()).isEqualTo("3 passed, 0 failed, 0 skipped");
        assertThat(baseline.catalogTest()).isEqualTo("StatementMonthRolloverTest: failed as expected (" + S1_EXCEPTION + ")");

        // Candidate: persisted with revision, diff and attempt number; accepted and left for Prompt 06.
        Patch patch = patches.latestFor(id).orElseThrow();
        assertThat(patch.attemptNo()).isEqualTo(1);
        assertThat(patch.baseVersion()).isEqualTo(d.revision());
        assertThat(patch.changedFiles()).containsExactly("src/main/java/bank/admin/StatementService.java");
        assertThat(patch.diff()).contains("+        return month.plusMonths(1).atDay(1);");
        Run candidate = all.get(1);
        assertThat(candidate.passed()).isTrue();
        assertThat(candidate.patchId()).isEqualTo(patch.id());
        assertThat(candidate.build()).isEqualTo("SUCCESS");
        assertThat(candidate.catalogTest()).isEqualTo("StatementMonthRolloverTest: passed");
        assertThat(patches.eventsFor(patch.id())).extracting(Patches.PatchEvent::kind).containsExactly("VALIDATION_PASSED", "ACCEPTED");
        assertThat(audit.forCycle(id)).extracting(AuditLog.Event::action).contains("PATCH_VALIDATED", "DEPLOYMENT_QUEUED");

        // Prompt 06: the baseline's tests are the expected set, the release is kept, and the risk comes from the diff.
        assertThat(baselineTests.expectedFor(id)).containsExactly("bank.admin.AdminWebTest#administers",
                "bank.admin.StatementPeriodTest#june", "bank.admin.StatementPeriodTest#february");
        Releases.Release release = releases.latestValidated(patch.id()).orElseThrow();
        assertThat(release.baseRevision()).isEqualTo(patch.baseVersion());
        assertThat(release.revision()).matches("src-[0-9a-f]{12}").isNotEqualTo(patch.baseVersion());
        assertThat(release.validationRunId()).isEqualTo(candidate.id());
        assertThat(store.has(release.jarSha256())).isTrue();
        assertThat(source.revision(release.revision()).exists("src/main/resources/fake-applied.diff")).isTrue();
        assertThat(lifecycle.get(id).riskLevel()).isEqualTo(RiskLevel.LOW);
        assertThat(patches.eventsFor(patch.id()).getLast().detail()).isEqualTo("Low: one file changed (StatementService) and no money class");
        assertThat(work.pendingFor(id)).get().extracting(WorkItem::kind).as("Low risk: eligible at once").isEqualTo(WorkKind.DEPLOY);

        // The validator got a clean copy each time, the targeted test after the patch, never Gemini.
        assertThat(validator.jobs).containsExactly(
                new FakeValidator.Job(true, false, List.of("StatementMonthRolloverTest.java")),
                new FakeValidator.Job(true, true, List.of("StatementMonthRolloverTest.java")));
        assertThat(model.requests).hasSize(2).allSatisfy(r -> assertThat(r.text()).doesNotContain("StatementMonthRolloverTest"));
        String diagnosisRequest = model.requests.getFirst().text();
        assertThat(diagnosisRequest).contains("<evidence>", S1_EXCEPTION, "<source file=\"src/main/java/bank/admin/StatementService.java\"",
                "51:         return LocalDate.of(month.getYear(), month.getMonthValue() + 1, 1);");
        assertThat(model.lastPatchRequest().text()).contains("<diagnosis>", "class: bank.admin.StatementService",
                "static LocalDate periodEnd(YearMonth month)", "Path for the diff headers: src/main/java/bank/admin/StatementService.java");
    }

    @Test
    void aFailedBaselineEndsUnresolvedWithoutAPatchRequest() {
        long regressionBroken = s1Cycle();
        model.then(S1_DIAGNOSIS);
        validator.then(FakeValidator.regressionFails(false));
        drive(regressionBroken);
        assertThat(lifecycle.get(regressionBroken).status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(runs.forCycle(regressionBroken)).singleElement().satisfies(r -> {
            assertThat(r.passed()).isFalse();
            assertThat(r.summary()).startsWith("regression suite 2 passed, 1 failed, 0 skipped");
        });

        long notReproduced = s1Cycle();
        model.then(S1_DIAGNOSIS);
        validator.then(FakeValidator.catalogPassesOnBaseline());
        drive(notReproduced);
        assertThat(lifecycle.get(notReproduced).status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(lastNote(notReproduced)).isEqualTo("Baseline failed: StatementMonthRolloverTest: passed, so the fault is not reproduced");

        assertThat(model.patchRequests()).isZero();
        assertThat(patches.countFor(regressionBroken) + patches.countFor(notReproduced)).isZero();
    }

    @Test
    void unmatchedUsesTheRegressionSuiteOnly() {
        long id = unmatchedCycle();
        String fix = """
                {"summary": "Take at most five customers.", "diff": "--- a/src/main/java/bank/admin/ReportService.java\\n+++ b/src/main/java/bank/admin/ReportService.java\\n@@ -27,1 +27,1 @@\\n-        return ranked.subList(0, TOP_CUSTOMERS);\\n+        return ranked.subList(0, Math.min(TOP_CUSTOMERS, ranked.size()));\\n"}""";
        model.then(S3_DIAGNOSIS, fix);
        validator.then(FakeValidator.suitePasses(false), FakeValidator.suitePasses(true));

        drive(id);

        assertThat(lifecycle.get(id).status()).as("Unmatched is High risk").isEqualTo(CycleStatus.AWAITING_APPROVAL);
        assertThat(lifecycle.get(id).riskLevel()).isEqualTo(RiskLevel.HIGH);
        assertThat(cycles.history(id).getFirst().note()).startsWith("High: the fault is Unmatched");
        assertThat(runs.forCycle(id)).hasSize(2).allSatisfy(r -> {
            assertThat(r.passed()).isTrue();
            assertThat(r.catalogTest()).isEqualTo("not applicable: no catalogue test for an Unmatched problem");
        });
        assertThat(validator.jobs).extracting(FakeValidator.Job::catalogTests).containsOnly(List.of());
        assertThat(model.requests.getFirst().text()).contains("UNMATCHED", "ReportService.java");
    }

    @Test
    void aForbiddenFileEditIsRejectedAndTheNextRequestSaysWhy() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, POM_EDIT, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.candidatePasses());

        drive(id);

        List<Run> all = runs.forCycle(id);
        assertThat(all).hasSize(3);
        Run rejected = all.get(1);
        assertThat(rejected.passed()).isFalse();
        assertThat(rejected.build()).isEqualTo("NOT_RUN");
        assertThat(rejected.summary()).isEqualTo("protected file changed: pom.xml, src/test/java/bank/admin/StatementPeriodTest.java");
        assertThat(validator.jobs).as("the validator never saw the forbidden patch").hasSize(2);
        assertThat(model.requests.get(2).text()).contains("<previous-attempt number=\"1\">", "protected file changed: pom.xml");
        assertThat(lifecycle.get(id).failedAttempts()).isEqualTo(1);
        assertThat(all.get(2).passed()).isTrue();
        assertThat(patches.latestFor(id).orElseThrow().attemptNo()).isEqualTo(2);
    }

    @Test
    void aFailedBuildAndAFailedTestAreRetriedWithTheirOutput() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, S1_FIX, S1_FIX, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.buildFails(), FakeValidator.regressionFails(true),
                FakeValidator.candidatePasses());

        drive(id);

        List<Run> all = runs.forCycle(id);
        assertThat(all).extracting(Run::summary).containsExactly(
                all.getFirst().summary(), "build failed", "regression suite 2 passed, 1 failed, 0 skipped",
                "build succeeded; regression suite 3 passed, 0 failed, 0 skipped; StatementMonthRolloverTest: passed");
        assertThat(model.requests.get(2).text()).contains("<result>build failed</result>", "StatementService.java:[51,44] ';' expected");
        assertThat(model.requests.get(3).text()).contains("bank.admin.AdminWebTest.administers FAILED", "AssertionFailedError");
        RepairCycle cycle = lifecycle.get(id);
        assertThat(cycle.failedAttempts()).isEqualTo(2);
        assertThat(cycle.status()).isEqualTo(CycleStatus.VALIDATING);
        assertThat(patches.latestFor(id).orElseThrow().attemptNo()).isEqualTo(3);
    }

    @Test
    void aStageTimeoutIsAFailedAttempt() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, S1_FIX, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.timesOut(), FakeValidator.candidatePasses());

        drive(id);

        Run timedOut = runs.forCycle(id).get(1);
        assertThat(timedOut.passed()).isFalse();
        assertThat(timedOut.summary()).isEqualTo("stage time limit (5m) exceeded while the validator was running");
        assertThat(lifecycle.get(id).failedAttempts()).isEqualTo(1);
        assertThat(lifecycle.get(id).status()).isEqualTo(CycleStatus.VALIDATING);
    }

    @Test
    void theAttemptLimitEndsTheCycleUnresolvedWithNoFurtherRequest() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, S1_FIX, S1_FIX, S1_FIX, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.buildFails(), FakeValidator.catalogStillFails(),
                FakeValidator.catalogStillFails());

        drive(id);

        RepairCycle cycle = lifecycle.get(id);
        assertThat(cycle.status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(cycle.failedAttempts()).isEqualTo(3);
        assertThat(model.patchRequests()).as("no 4th patch request").isEqualTo(3);
        assertThat(patches.countFor(id)).isEqualTo(3);
        assertThat(runs.forCycle(id)).filteredOn(r -> !r.passed()).hasSize(3);
        assertThat(lastNote(id)).startsWith("Attempt limit reached (3 of 3): attempt 3: StatementMonthRolloverTest: still fails");
        // D-01: Gemini learns the hidden test still fails, never what it checks.
        assertThat(model.lastPatchRequest().text()).contains("hidden reproduction test still fails with java.time.DateTimeException")
                .doesNotContain("StatementMonthRolloverTest");
    }

    @Test
    void anUncheckableDiagnosisOrUnusableAnswerIsAFailedAttemptAndTheStageIsRetried() {
        long id = s1Cycle();
        String wrongClass = S1_DIAGNOSIS.replace("bank.admin.StatementService", "bank.admin.LedgerService");
        String wrongQuote = S1_DIAGNOSIS.replace("valid values 1 - 12): 13", "made up").replace("StatementService.java:51", "Other.java:1");
        model.then(wrongClass, "not json", new StageFailure("Gemini error 503 UNAVAILABLE: high demand"));

        drive(id);

        RepairCycle cycle = lifecycle.get(id);
        assertThat(cycle.status()).isEqualTo(CycleStatus.UNRESOLVED);
        assertThat(diagnoses.latestFor(id)).isEmpty();
        assertThat(audit.forCycle(id)).filteredOn(e -> e.action().equals("ATTEMPT_FAILED")).extracting(AuditLog.Event::detail)
                .containsExactly(
                        "Failed attempt 1 of 3: diagnosis: diagnosis rejected: class bank.admin.LedgerService does not exist in revision "
                                + source.current().revision(),
                        "Failed attempt 2 of 3: diagnosis: unusable answer: invalid JSON",
                        "Failed attempt 3 of 3: diagnosis: Gemini error 503 UNAVAILABLE: high demand");

        long other = s1Cycle();
        model.then(wrongQuote, S1_DIAGNOSIS);
        validator.then(FakeValidator.regressionFails(false));
        drive(other);
        assertThat(lifecycle.get(other).failedAttempts()).isEqualTo(1);
        assertThat(auditDetails(other)).anyMatch(d -> d.contains("neither the log quote nor the stack frame appears in the evidence"));
        assertThat(diagnoses.latestFor(other)).isPresent();
    }

    @Test
    void aCandidateIsRejectedWhenOneExpectedReportIsMissingEvenIfEveryOtherTestPasses() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, S1_FIX, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.reportMissing(), FakeValidator.candidatePasses());

        drive(id);

        Run missing = runs.forCycle(id).get(1);
        assertThat(missing.passed()).isFalse();
        assertThat(missing.regression()).isEqualTo("1 passed, 0 failed, 0 skipped; 2 expected tests did not run");
        assertThat(missing.summary()).startsWith("regression suite 1 passed, 0 failed, 0 skipped; 2 expected tests did not run "
                + "(bank.admin.StatementPeriodTest#june, bank.admin.StatementPeriodTest#february)");
        assertThat(model.requests.get(2).text()).contains("These regression tests did not run: bank.admin.StatementPeriodTest#june");
        assertThat(lifecycle.get(id).failedAttempts()).isEqualTo(1);
        assertThat(runs.forCycle(id).get(2).passed()).isTrue();
    }

    @Test
    void aCandidateWhoseJarChangedAfterTheBuildIsRejected() {
        long id = s1Cycle();
        model.then(S1_DIAGNOSIS, S1_FIX);
        validator.then(FakeValidator.knownBaseline(), FakeValidator.releaseSwapped());

        drive(id);

        Run swapped = runs.forCycle(id).get(1);
        assertThat(swapped.passed()).isFalse();
        assertThat(swapped.summary()).startsWith("release not verified: the release jar's SHA-256 is");
        assertThat(releases.latestValidated(patches.latestFor(id).orElseThrow().id())).isEmpty();
    }

    @Test
    void theWorkerRunsTheFourStagesWhenTheModelIsConfigured() {
        assertThat(worker.handledKinds()).contains(WorkKind.ANALYZE, WorkKind.BASELINE, WorkKind.GENERATE_PATCH, WorkKind.VALIDATE);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    /** Runs the cycle's queued jobs one by one, the way the worker does, until none is left. */
    private void drive(long cycleId) {
        for (int step = 0; step < 20; step++) {
            Optional<WorkItem> next = work.pendingFor(cycleId);
            if (next.isEmpty() || next.get().kind() == WorkKind.DEPLOY || !work.claim(next.get().id())) {
                return; // deployment belongs to the release manager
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

    private long s1Cycle() {
        String tag = TestDatabase.uniqueTag();
        long id = lifecycle.openOrJoin(S1, "StatementService.periodEnd() throws DateTimeException", S1_EXCEPTION + " " + tag,
                "Evidence matched " + S1).cycle().id();
        LogEntry entry = new LogEntry(Instant.now(), "ERROR", BankLog.TOMCAT, "exec-1", BankLog.S1_MESSAGE, BankLog.S1_TRACE);
        evidence.insert("test:" + tag, "bank.log", entry, Instant.now(), S1, id);
        return id;
    }

    private long unmatchedCycle() {
        String tag = TestDatabase.uniqueTag();
        String trace = "java.lang.IndexOutOfBoundsException: toIndex = 5\n\tat java.base/java.util.ArrayList.subList(ArrayList.java:1190)\n"
                + "\tat bank.admin.ReportService.topCustomers(ReportService.java:27)\n\tat bank.admin.AdminPages.topCustomers(AdminPages.java:182)\n";
        long id = lifecycle.openOrJoin("UNMATCHED", "ReportService.topCustomers() throws IndexOutOfBoundsException",
                "java.lang.IndexOutOfBoundsException: toIndex = 5 " + tag, "Unhandled error matched no catalogue rule").cycle().id();
        LogEntry entry = new LogEntry(Instant.now(), "ERROR", BankLog.TOMCAT, "exec-2",
                "Servlet.service() threw exception [java.lang.IndexOutOfBoundsException: toIndex = 5] with root cause", trace);
        evidence.insert("test:" + tag, "bank.log", entry, Instant.now(), "UNMATCHED", id);
        return id;
    }

    /** The note on the cycle's latest status change. */
    private String lastNote(long cycleId) {
        return cycles.history(cycleId).getFirst().note();
    }

    private List<String> auditDetails(long cycleId) {
        return audit.forCycle(cycleId).stream().map(AuditLog.Event::detail).toList();
    }
}
