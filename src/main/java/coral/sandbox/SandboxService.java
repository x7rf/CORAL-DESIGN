package coral.sandbox;

import static coral.lifecycle.LifecycleService.SYSTEM;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;

import coral.audit.AuditLog;
import coral.config.CoralProperties;
import coral.deployment.ReleaseStore;
import coral.deployment.Releases;
import coral.detection.ProblemCatalogue;
import coral.detection.ProblemCatalogue.ProblemType;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RiskPolicy;
import coral.repair.Diagnoses;
import coral.repair.Patches;
import coral.repair.Patches.Patch;
import coral.sandbox.TargetSource.Snapshot;
import coral.sandbox.TestReports.Outcome;
import coral.sandbox.TestReports.TestCase;
import coral.worker.Deadline;
import coral.worker.StageFailure;

/**
 * The two validator stages.
 * <ul>
 *   <li><b>Baseline</b> (Localized, FR-07, D-01): on a clean copy of the cycle's revision the regression suite must
 *   pass and, for a known problem type, its catalogue test must fail for the expected reason. Otherwise the cycle is
 *   Unresolved and no patch is requested.</li>
 *   <li><b>Validation</b> (Validating, FR-09, FR-10): the candidate is applied to a fresh copy; it is accepted only if
 *   it changes application source alone, builds, runs and passes every regression test the baseline ran and, for a
 *   known type, the catalogue test. Missing, unreadable or incomplete results reject it. A failed candidate is one
 *   failed attempt.</li>
 * </ul>
 * A passing candidate's release (the patched source and the jar built from it) is kept and recorded, its risk is
 * classified from the files that actually changed (FR-13), and it becomes eligible for deployment or awaits approval.
 * {@link #revalidate} re-applies a queued patch to a newer running release before it deploys (D-03).
 */
@Service
public class SandboxService {

    /** One validator verdict, as saved in validation_run. {@code output} is the failure output given to Gemini. */
    public record Verdict(boolean passed, String build, String regression, String catalogTest, String summary, String output,
                          List<String> changedFiles, List<String> testIds, ReleaseArtifacts.Candidate release) {

        public Verdict(boolean passed, String build, String regression, String catalogTest, String summary, String output) {
            this(passed, build, regression, catalogTest, summary, output, List.of(), List.of(), null);
        }

        static Verdict rejected(String reason, String output) {
            return new Verdict(false, "NOT_RUN", "not run", "not run", reason, output);
        }

        Verdict failed(String reason) {
            return new Verdict(false, build, regression, catalogTest, reason, reason, changedFiles, testIds, null);
        }
    }

    /** The result of re-validating a queued patch on a newer release (D-03). */
    public record Revalidation(boolean passed, String summary, Long releaseId) {
    }

    private static final Logger log = LoggerFactory.getLogger(SandboxService.class);
    static final int MAX_OUTPUT = 6000;

    private final LifecycleService lifecycle;
    private final Diagnoses diagnoses;
    private final Patches patches;
    private final ValidationRuns runs;
    private final TargetSource source;
    private final Validator validator;
    private final ProblemCatalogue catalogue;
    private final SandboxProperties properties;
    private final CoralProperties coral;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final BaselineTests baselineTests;
    private final Releases releases;
    private final ReleaseStore store;
    private final RiskPolicy risk;

    public SandboxService(LifecycleService lifecycle, Diagnoses diagnoses, Patches patches, ValidationRuns runs,
                          TargetSource source, Validator validator, ProblemCatalogue catalogue, SandboxProperties properties,
                          CoralProperties coral, AuditLog audit, TransactionTemplate tx, Clock clock,
                          BaselineTests baselineTests, Releases releases, ReleaseStore store, RiskPolicy risk) {
        this.lifecycle = lifecycle;
        this.diagnoses = diagnoses;
        this.patches = patches;
        this.runs = runs;
        this.source = source;
        this.validator = validator;
        this.catalogue = catalogue;
        this.properties = properties;
        this.coral = coral;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        this.baselineTests = baselineTests;
        this.releases = releases;
        this.store = store;
        this.risk = risk;
    }

    /** BASELINE job: Localized → Repairing when the baseline holds, otherwise Unresolved. */
    public void baseline(long cycleId) {
        RepairCycle cycle = lifecycle.get(cycleId);
        if (cycle.status() != CycleStatus.LOCALIZED) {
            return;
        }
        Deadline deadline = Deadline.after(coral.stageTimeLimit(), clock);
        Instant started = clock.instant();
        try {
            String revision = diagnoses.latestFor(cycleId)
                    .orElseThrow(() -> new StageFailure("the cycle has no diagnosis")).revision();
            ProblemType type = knownType(cycle);
            Verdict verdict = runHarness(cycleId, "baseline", source.revision(revision), null, type, null, deadline);
            log.info("Cycle #{} baseline on {}: {}", cycleId, revision, verdict.summary());
            tx.executeWithoutResult(status -> {
                long runId = runs.save(cycleId, null, revision, verdict, started, clock.instant());
                if (verdict.passed()) {
                    baselineTests.save(cycleId, runId, verdict.testIds());
                    lifecycle.transition(cycleId, CycleStatus.LOCALIZED, CycleStatus.REPAIRING, SYSTEM, "Baseline passed: " + verdict.summary());
                } else {
                    lifecycle.transition(cycleId, CycleStatus.LOCALIZED, CycleStatus.UNRESOLVED, SYSTEM, "Baseline failed: " + verdict.summary());
                }
            });
        } catch (StageFailure e) {
            log.warn("Cycle #{} baseline could not run: {}", cycleId, e.getMessage());
            lifecycle.recordFailedAttempt(cycleId, "baseline: " + e.getMessage());
        }
    }

    /** VALIDATE job: checks the latest candidate. A failure is one failed attempt (back to Repairing, or Unresolved). */
    public void validate(long cycleId) {
        RepairCycle cycle = lifecycle.get(cycleId);
        Patch patch = patches.latestFor(cycleId).orElse(null);
        if (cycle.status() != CycleStatus.VALIDATING || patch == null || runs.forPatch(patch.id()).isPresent()) {
            return;
        }
        Deadline deadline = Deadline.after(coral.stageTimeLimit(), clock);
        Instant started = clock.instant();
        Verdict verdict;
        List<String> forbidden = PatchPaths.forbidden(patch.changedFiles());
        if (!forbidden.isEmpty()) {
            verdict = Verdict.rejected("protected file changed: " + String.join(", ", forbidden),
                    "Only files under src/main/java may change. The patch changed: " + String.join(", ", forbidden));
        } else {
            try {
                ProblemType type = knownType(cycle);
                verdict = runHarness(cycleId, "attempt-" + patch.attemptNo(), source.revision(patch.baseVersion()),
                        patch.diff(), type, expectedTests(cycleId), deadline);
            } catch (StageFailure e) {
                verdict = Verdict.rejected(e.getMessage(), null);
            }
        }
        Verdict result = verdict;
        log.info("Cycle #{} attempt {}: {}", cycleId, patch.attemptNo(), result.summary());
        tx.executeWithoutResult(status -> {
            long runId = runs.save(cycleId, patch.id(), patch.baseVersion(), result, started, clock.instant());
            if (result.passed()) {
                patches.recordEvent(patch.id(), "VALIDATION_PASSED", result.summary());
                ReleaseArtifacts.Candidate release = result.release();
                releases.insertValidated(release.revision(), release.jarSha256(), cycleId, patch.id(), patch.baseVersion(), runId);
                audit.record(cycleId, SYSTEM, "PATCH_VALIDATED", "Attempt " + patch.attemptNo() + " passed validation on "
                        + patch.baseVersion() + "; release " + release.revision() + ", jar sha256 " + release.jarSha256());
                List<String> changed = result.changedFiles().isEmpty() ? patch.changedFiles() : result.changedFiles();
                lifecycle.acceptValidatedPatch(cycleId, patch.id(), risk.assess(cycle.isUnmatched(), changed));
            } else {
                patches.recordEvent(patch.id(), "VALIDATION_FAILED", result.summary());
                lifecycle.recordFailedAttempt(cycleId, "attempt " + patch.attemptNo() + ": " + result.summary());
            }
        });
    }

    /**
     * D-03: the running release changed while this patch waited in the queue. Re-applies the same diff to the running
     * release and runs the full validation again, with the same expected tests and targeted test. No Gemini call and
     * no status change; the result joins the patch's validation history. A pass records a new release built on the
     * running one; the diff must still change exactly the files the reviewed patch changed.
     */
    public Revalidation revalidate(long cycleId, Patch patch, String runningRelease) {
        RepairCycle cycle = lifecycle.get(cycleId);
        Deadline deadline = Deadline.after(coral.stageTimeLimit(), clock);
        Instant started = clock.instant();
        Verdict verdict;
        try {
            verdict = runHarness(cycleId, "revalidate-" + patch.attemptNo(), source.ofRelease(runningRelease), patch.diff(),
                    knownType(cycle), expectedTests(cycleId), deadline);
            if (verdict.passed() && !new java.util.TreeSet<>(verdict.changedFiles()).equals(new java.util.TreeSet<>(patch.changedFiles()))) {
                verdict = verdict.failed("on " + runningRelease + " the diff changes " + verdict.changedFiles()
                        + ", not the reviewed " + patch.changedFiles());
            }
        } catch (StageFailure e) {
            verdict = Verdict.rejected(e.getMessage(), null);
        }
        Verdict result = verdict;
        log.info("Cycle #{} re-validation of attempt {} on {}: {}", cycleId, patch.attemptNo(), runningRelease, result.summary());
        return tx.execute(status -> {
            long runId = runs.save(cycleId, patch.id(), runningRelease, result, started, clock.instant());
            Long releaseId = null;
            if (result.passed()) {
                releaseId = releases.insertValidated(result.release().revision(), result.release().jarSha256(), cycleId,
                        patch.id(), runningRelease, runId);
                patches.recordEvent(patch.id(), "REVALIDATION_PASSED", "On " + runningRelease + ": " + result.summary());
            } else {
                patches.recordEvent(patch.id(), "REVALIDATION_FAILED", "On " + runningRelease + ": " + result.summary());
            }
            return new Revalidation(result.passed(), result.summary(), releaseId);
        });
    }

    /** The baseline's test identities; a candidate cannot be judged without them. */
    private Set<String> expectedTests(long cycleId) {
        Set<String> expected = baselineTests.expectedFor(cycleId);
        if (expected.isEmpty()) {
            throw new StageFailure("no baseline test list is recorded for this cycle");
        }
        return expected;
    }

    private ProblemType knownType(RepairCycle cycle) {
        if (cycle.isUnmatched()) {
            return null;
        }
        return catalogue.find(cycle.problemType())
                .orElseThrow(() -> new StageFailure("problem type " + cycle.problemType() + " is not in the catalogue"));
    }

    /** Prepares a job folder, runs the validator and judges its output. The folder is always removed afterwards. */
    private Verdict runHarness(long cycleId, String label, Snapshot snapshot, String diff, ProblemType type,
                               Set<String> expected, Deadline deadline) {
        Path job = properties.workDir().resolve("jobs")
                .resolve("cycle-" + cycleId + "-" + label + "-" + UUID.randomUUID().toString().substring(0, 8));
        try {
            Files.createDirectories(job.resolve("output"));
            TargetSource.copy(snapshot, job.resolve("input").resolve("source"));
            if (diff != null) {
                Files.writeString(job.resolve("input").resolve("candidate.diff"), diff, StandardCharsets.UTF_8);
            }
            if (type != null) {
                Path catalog = Files.createDirectories(job.resolve("input").resolve("catalog"));
                Files.copy(type.testFile(), catalog.resolve(type.test() + ".java"));
            }
            Validator.Run run = validator.run(job, deadline.remaining());
            if (run.timedOut()) {
                throw new StageFailure(deadline.exceeded("while the validator was running"));
            }
            if (run.error() != null) {
                throw new StageFailure("validator: " + run.error());
            }
            Verdict verdict = judge(job.resolve("output"), type, diff == null ? null : expected, run.console());
            if (verdict.passed() && verdict.release() != null) {
                // Keep the release before the job folder goes: its jar by checksum, its source under its release id.
                ReleaseArtifacts.Candidate r = verdict.release();
                store.keep(r.jar(), r.jarSha256());
                source.save(r.source(), r.revision());
            }
            return verdict;
        } catch (IOException e) {
            throw new StageFailure("could not prepare the validator job: " + e.getMessage(), e);
        } finally {
            FileSystemUtils.deleteRecursively(job.toFile());
        }
    }

    /**
     * Applies the FR-07 / FR-10 rules to the harness's summary, build log and test reports. {@code expected} is null for
     * a baseline; for a candidate it holds the baseline's tests, each of which must run and pass again.
     */
    static Verdict judge(Path output, ProblemType type, Set<String> expected, String console) throws IOException {
        boolean candidate = expected != null;
        Properties summary = new Properties();
        Path summaryFile = output.resolve("summary.properties");
        if (!Files.isRegularFile(summaryFile)) {
            throw new StageFailure("the validator produced no result");
        }
        try (Reader reader = Files.newBufferedReader(summaryFile, StandardCharsets.UTF_8)) {
            summary.load(reader);
        }
        String detail = summary.getProperty("detail", "");
        switch (summary.getProperty("patch", "NONE")) {
            case "NOT_APPLIED" -> { return Verdict.rejected("patch does not apply: " + detail, detail); }
            case "EMPTY" -> { return Verdict.rejected("the patch changes no file", detail); }
            default -> { }
        }
        if ("CHANGED".equals(summary.getProperty("protected"))) {
            return Verdict.rejected(detail, "Only files under src/main/java may change. " + detail);
        }
        String build = summary.getProperty("build", "NOT_RUN");
        if ("NOT_RUN".equals(build)) {
            throw new StageFailure("validator: " + detail);
        }
        String catalogName = type == null ? null : type.test();
        if ("FAILURE".equals(build)) {
            return new Verdict(false, "FAILURE", "not run", catalogName == null ? "not applicable" : catalogName + ": not run",
                    "build failed", buildErrors(output.resolve("build.log")));
        }

        List<String> changed = List.of(summary.getProperty("changed", "").trim().split("\\s+")).stream()
                .filter(f -> !f.isEmpty()).toList();
        List<TestCase> cases = TestReports.read(output.resolve("reports"));
        List<TestCase> regression = cases.stream().filter(c -> !isCatalogTest(c, catalogName)).toList();
        long failed = regression.stream().filter(c -> c.outcome() == Outcome.FAILED).count();
        long skipped = regression.stream().filter(c -> c.outcome() == Outcome.SKIPPED).count();
        long passed = regression.size() - failed - skipped;
        List<String> ids = regression.stream().map(TestCase::id).distinct().toList();
        List<String> missing = candidate ? expected.stream().filter(id -> !ids.contains(id)).toList() : List.of();
        String regressionText = passed + " passed, " + failed + " failed, " + skipped + " skipped"
                + (missing.isEmpty() ? "" : "; " + missing.size() + " expected " + (missing.size() == 1 ? "test" : "tests")
                + " did not run");
        boolean regressionOk = !regression.isEmpty() && failed == 0 && skipped == 0 && missing.isEmpty();

        String catalogText;
        boolean catalogOk;
        String catalogFeedback = "";
        if (type == null) {
            catalogText = "not applicable: no catalogue test for an Unmatched problem";
            catalogOk = true;
        } else {
            List<TestCase> own = cases.stream().filter(c -> isCatalogTest(c, catalogName)).toList();
            TestCase failure = own.stream().filter(c -> c.outcome() == Outcome.FAILED).findFirst().orElse(null);
            if (own.isEmpty()) {
                catalogText = catalogName + ": did not run";
                catalogOk = false;
            } else if (!candidate) {
                catalogOk = failure != null && type.rule().matcher(failure.failureText()).find();
                catalogText = failure == null ? catalogName + ": passed, so the fault is not reproduced"
                        : catalogOk ? catalogName + ": failed as expected (" + firstLine(failure) + ")"
                        : catalogName + ": failed for another reason (" + firstLine(failure) + ")";
            } else {
                catalogOk = failure == null && own.stream().allMatch(c -> c.outcome() == Outcome.PASSED);
                catalogText = catalogOk ? catalogName + ": passed" : catalogName + ": still fails";
                if (failure != null) {
                    // D-01: Gemini learns that the hidden test still fails and how, never the test itself.
                    catalogFeedback = "The fault's hidden reproduction test still fails with " + failure.type() + ".\n";
                }
            }
        }
        boolean ok = regressionOk && catalogOk;
        String verdictText = ok
                ? "build succeeded; regression suite " + regressionText + "; " + catalogText
                : !regressionOk ? "regression suite " + (regression.isEmpty() ? "did not run" : regressionText)
                        + (missing.isEmpty() ? "" : " (" + String.join(", ", missing.stream().limit(3).toList())
                        + (missing.size() > 3 ? ", …" : "") + ")")
                        + (catalogOk ? "" : "; " + catalogText)
                : catalogText;
        String feedback = catalogFeedback
                + (missing.isEmpty() ? "" : "These regression tests did not run: " + String.join(", ", missing) + "\n")
                + regression.stream().filter(c -> c.outcome() != Outcome.PASSED)
                .limit(3).map(c -> c.className() + "." + c.name() + " " + c.outcome() + ":\n" + clip(c.failureText(), 1500))
                .collect(Collectors.joining("\n"));
        ReleaseArtifacts.Candidate release = null;
        if (ok && candidate) {
            try {
                release = ReleaseArtifacts.verify(output, summary, console);
            } catch (ReleaseArtifacts.Unverified e) {
                String reason = "release not verified: " + e.getMessage();
                return new Verdict(false, build, regressionText, catalogText, reason, reason, changed, ids, null);
            }
        }
        return new Verdict(ok, build, regressionText, catalogText, verdictText, ok ? null : clip(feedback, MAX_OUTPUT),
                changed, ids, release);
    }

    private static boolean isCatalogTest(TestCase c, String catalogName) {
        return catalogName != null && (c.className().equals(catalogName) || c.className().endsWith("." + catalogName));
    }

    private static String firstLine(TestCase c) {
        return c.type() + ": " + (c.message() == null ? "" : c.message().lines().findFirst().orElse(""));
    }

    /** The compiler's error lines, which is what Gemini needs to fix a build failure. */
    private static String buildErrors(Path buildLog) throws IOException {
        if (!Files.isRegularFile(buildLog)) {
            return "";
        }
        List<String> lines = Files.readAllLines(buildLog, StandardCharsets.UTF_8);
        String errors = lines.stream().filter(l -> l.startsWith("[ERROR]") && !l.contains("-> [Help") && !l.contains("Re-run Maven")
                && !l.contains("For more information") && !l.contains("To see the full stack trace"))
                .distinct().limit(30).collect(Collectors.joining("\n"));
        return clip(errors.isBlank() ? String.join("\n", lines.subList(Math.max(0, lines.size() - 30), lines.size())) : errors, MAX_OUTPUT);
    }

    static String clip(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max) + "\n… (clipped)";
    }
}
