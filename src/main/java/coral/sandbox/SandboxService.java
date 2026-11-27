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
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;

import coral.audit.AuditLog;
import coral.config.CoralProperties;
import coral.detection.ProblemCatalogue;
import coral.detection.ProblemCatalogue.ProblemType;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.RepairCycle;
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
 *   it changes application source alone, builds, and passes the regression suite and, for a known type, the catalogue
 *   test. A failed candidate is one failed attempt.</li>
 * </ul>
 * An accepted patch stays in Validating, recorded as VALIDATION_PASSED, for risk classification and deployment.
 */
@Service
public class SandboxService {

    /** One validator verdict, as saved in validation_run. {@code output} is the failure output given to Gemini. */
    public record Verdict(boolean passed, String build, String regression, String catalogTest, String summary, String output) {

        static Verdict rejected(String reason, String output) {
            return new Verdict(false, "NOT_RUN", "not run", "not run", reason, output);
        }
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

    public SandboxService(LifecycleService lifecycle, Diagnoses diagnoses, Patches patches, ValidationRuns runs,
                          TargetSource source, Validator validator, ProblemCatalogue catalogue, SandboxProperties properties,
                          CoralProperties coral, AuditLog audit, TransactionTemplate tx, Clock clock) {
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
            Verdict verdict = runHarness(cycleId, "baseline", source.revision(revision), null, type, deadline);
            log.info("Cycle #{} baseline on {}: {}", cycleId, revision, verdict.summary());
            tx.executeWithoutResult(status -> {
                runs.save(cycleId, null, revision, verdict, started, clock.instant());
                if (verdict.passed()) {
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
                        patch.diff(), type, deadline);
            } catch (StageFailure e) {
                verdict = Verdict.rejected(e.getMessage(), null);
            }
        }
        Verdict result = verdict;
        log.info("Cycle #{} attempt {}: {}", cycleId, patch.attemptNo(), result.summary());
        tx.executeWithoutResult(status -> {
            runs.save(cycleId, patch.id(), patch.baseVersion(), result, started, clock.instant());
            if (result.passed()) {
                patches.recordEvent(patch.id(), "VALIDATION_PASSED", result.summary());
                audit.record(cycleId, SYSTEM, "PATCH_VALIDATED", "Attempt " + patch.attemptNo()
                        + " passed validation on " + patch.baseVersion() + "; it waits for risk classification and deployment");
            } else {
                patches.recordEvent(patch.id(), "VALIDATION_FAILED", result.summary());
                lifecycle.recordFailedAttempt(cycleId, "attempt " + patch.attemptNo() + ": " + result.summary());
            }
        });
    }

    private ProblemType knownType(RepairCycle cycle) {
        if (cycle.isUnmatched()) {
            return null;
        }
        return catalogue.find(cycle.problemType())
                .orElseThrow(() -> new StageFailure("problem type " + cycle.problemType() + " is not in the catalogue"));
    }

    /** Prepares a job folder, runs the validator and judges its output. The folder is always removed afterwards. */
    private Verdict runHarness(long cycleId, String label, Snapshot snapshot, String diff, ProblemType type, Deadline deadline) {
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
            return judge(job.resolve("output"), type, diff != null);
        } catch (IOException e) {
            throw new StageFailure("could not prepare the validator job: " + e.getMessage(), e);
        } finally {
            FileSystemUtils.deleteRecursively(job.toFile());
        }
    }

    /** Applies the FR-07 / FR-10 rules to the harness's summary, build log and test reports. */
    static Verdict judge(Path output, ProblemType type, boolean candidate) throws IOException {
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

        List<TestCase> cases = TestReports.read(output.resolve("reports"));
        List<TestCase> regression = cases.stream().filter(c -> !isCatalogTest(c, catalogName)).toList();
        long failed = regression.stream().filter(c -> c.outcome() == Outcome.FAILED).count();
        long skipped = regression.stream().filter(c -> c.outcome() == Outcome.SKIPPED).count();
        long passed = regression.size() - failed - skipped;
        String regressionText = passed + " passed, " + failed + " failed, " + skipped + " skipped";
        boolean regressionOk = !regression.isEmpty() && failed == 0 && skipped == 0;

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
                        + (catalogOk ? "" : "; " + catalogText)
                : catalogText;
        String feedback = catalogFeedback + regression.stream().filter(c -> c.outcome() != Outcome.PASSED)
                .limit(3).map(c -> c.className() + "." + c.name() + " " + c.outcome() + ":\n" + clip(c.failureText(), 1500))
                .collect(Collectors.joining("\n"));
        return new Verdict(ok, build, regressionText, catalogText, verdictText, ok ? null : clip(feedback, MAX_OUTPUT));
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
