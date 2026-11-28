package coral.repair;

import coral.deployment.ReleaseStore;
import coral.sandbox.PatchPaths;
import coral.sandbox.TargetSource;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import coral.sandbox.Validator;

/**
 * Stands in for the Docker validator. Each scripted run writes what the real harness would write (summary.properties,
 * build.log, JUnit XML reports), so the real verdict rules in SandboxService judge it. It also records each job's input.
 */
public class FakeValidator implements Validator {

    /** What one job looked like when CORAL handed it over. */
    public record Job(boolean hasSource, boolean hasDiff, List<String> catalogTests) {
    }

    public interface Script {
        Run write(Path output) throws IOException;
    }

    private final Deque<Script> scripts = new ArrayDeque<>();
    public final List<Job> jobs = new ArrayList<>();

    public synchronized FakeValidator then(Script... next) {
        scripts.addAll(List.of(next));
        return this;
    }

    public synchronized void reset() {
        scripts.clear();
        jobs.clear();
    }

    @Override
    public synchronized Run run(Path job, Duration timeLimit) {
        try {
            Path input = job.resolve("input");
            List<String> catalog = Files.isDirectory(input.resolve("catalog"))
                    ? Files.list(input.resolve("catalog")).map(p -> p.getFileName().toString()).sorted().toList() : List.of();
            jobs.add(new Job(Files.isRegularFile(input.resolve("source/pom.xml")),
                    Files.isRegularFile(input.resolve("candidate.diff")), catalog));
            Script script = scripts.poll();
            if (script == null) {
                return new Run(false, "fake validator has no run scripted", "");
            }
            return script.write(job.resolve("output"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- Scripted outcomes ----------------------------------------------------------------------------------

    static final String CATALOG = "bank.admin.StatementMonthRolloverTest";
    static final String S1_ERROR = "<error message=\"Invalid value for MonthOfYear (valid values 1 - 12): 13\" "
            + "type=\"java.time.DateTimeException\">java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13\n"
            + "\tat bank.admin.StatementService.periodEnd(StatementService.java:51)</error>";

    /** Regression suite passes; the catalogue test fails with the S1 error (a valid known-fault baseline). */
    public static Script knownBaseline() {
        return output -> finish(output, "NONE", "SUCCESS", regression(null), catalog(S1_ERROR));
    }

    /** Regression suite passes, no catalogue test (Unmatched). */
    public static Script suitePasses(boolean candidate) {
        return output -> finish(output, candidate ? "APPLIED" : "NONE", "SUCCESS", regression(null), null);
    }

    /** One regression test fails. */
    public static Script regressionFails(boolean candidate) {
        String failure = "<failure message=\"expected: &lt;SAR 60.00&gt; but was: &lt;SAR 0.00&gt;\" type=\"org.opentest4j.AssertionFailedError\">"
                + "org.opentest4j.AssertionFailedError: expected: &lt;SAR 60.00&gt; but was: &lt;SAR 0.00&gt;\n\tat bank.admin.AdminWebTest.administers(AdminWebTest.java:120)</failure>";
        return output -> finish(output, candidate ? "APPLIED" : "NONE", "SUCCESS", regression(failure), catalog(candidate ? null : S1_ERROR));
    }

    /** The catalogue test passes on the baseline: the fault is not reproduced. */
    public static Script catalogPassesOnBaseline() {
        return output -> finish(output, "NONE", "SUCCESS", regression(null), catalog(null));
    }

    /** A candidate that builds, passes the suite and fixes the fault. */
    public static Script candidatePasses() {
        return output -> finish(output, "APPLIED", "SUCCESS", regression(null), catalog(null));
    }

    /** A candidate that does not compile. */
    public static Script buildFails() {
        return output -> {
            Files.writeString(output.resolve("build.log"), "[INFO] Compiling 12 source files\n"
                    + "[ERROR] /home/validator/job/src/main/java/bank/admin/StatementService.java:[51,44] ';' expected\n"
                    + "[ERROR] -> [Help 1]\n");
            return finish(output, "APPLIED", "FAILURE", null, null);
        };
    }

    /** A candidate that builds but still fails the hidden catalogue test. */
    public static Script catalogStillFails() {
        return output -> finish(output, "APPLIED", "SUCCESS", regression(null), catalog(S1_ERROR));
    }

    /** A passing candidate, except that one regression report (two tests) is missing: the rest all pass. */
    public static Script reportMissing() {
        return output -> {
            Run run = finish(output, "APPLIED", "SUCCESS", regression(null), catalog(null));
            Files.delete(output.resolve("reports").resolve("TEST-1.xml"));
            return run;
        };
    }

    /** A passing candidate whose jar was changed after the harness printed its checksum. */
    public static Script releaseSwapped() {
        return output -> {
            Run run = finish(output, "APPLIED", "SUCCESS", regression(null), catalog(null));
            Files.writeString(output.resolve("release").resolve("bank.jar"), "a different jar");
            return run;
        };
    }

    /** The run is stopped at the stage time limit. */
    public static Script timesOut() {
        return output -> new Run(true, null, "still building");
    }

    private static String regression(String adminFailure) {
        return "<testsuite name=\"bank.admin.AdminWebTest\"><testcase classname=\"bank.admin.AdminWebTest\" name=\"administers\">"
                + (adminFailure == null ? "" : adminFailure) + "</testcase></testsuite>"
                + "<testsuite name=\"bank.admin.StatementPeriodTest\"><testcase classname=\"bank.admin.StatementPeriodTest\" name=\"june\"/>"
                + "<testcase classname=\"bank.admin.StatementPeriodTest\" name=\"february\"/></testsuite>";
    }

    private static String catalog(String error) {
        return "<testsuite name=\"" + CATALOG + "\"><testcase classname=\"" + CATALOG + "\" name=\"december\">"
                + (error == null ? "" : error) + "</testcase></testsuite>";
    }

    private static Run finish(Path output, String patch, String build, String regression, String catalog) throws IOException {
        Files.createDirectories(output.resolve("reports"));
        StringBuilder summary = new StringBuilder("patch=" + patch + "\nprotected=INTACT\nbuild=" + build + "\n");
        if (catalog != null) {
            summary.append("catalog_test=StatementMonthRolloverTest\n");
        }
        String console = "done";
        Path input = output.getParent().resolve("input");
        if ("APPLIED".equals(patch) && "SUCCESS".equals(build) && Files.isRegularFile(input.resolve("candidate.diff"))) {
            // What the harness exports for a candidate (D-11): the patched source, its id, and the jar built from it.
            // The fake cannot apply the diff, so it adds it as a resource, which gives the release its own id.
            String diff = Files.readString(input.resolve("candidate.diff"));
            Path source = output.resolve("release").resolve("source");
            FileSystemUtils.copyRecursively(input.resolve("source"), source);
            Files.createDirectories(source.resolve("src/main/resources"));
            Files.writeString(source.resolve("src/main/resources/fake-applied.diff"), diff);
            String revision = TargetSource.revisionOf(source);
            Path jar = output.resolve("release").resolve("bank.jar");
            Files.writeString(jar, "fake jar built from " + revision);
            String sha = ReleaseStore.sha256(jar);
            summary.append("changed=").append(String.join(" ", PatchPaths.files(diff))).append('\n');
            summary.append("release_revision=").append(revision).append("\nrelease_jar_sha256=").append(sha).append('\n');
            console = "Packaging release " + revision + "\nRELEASE_REVISION=" + revision + "\nRELEASE_JAR_SHA256=" + sha + "\ndone";
        }
        Files.writeString(output.resolve("summary.properties"), summary.toString());
        int n = 0;
        for (String suite : (regression == null ? "" : regression).split("(?<=</testsuite>)")) {
            if (!suite.isBlank()) {
                Files.writeString(output.resolve("reports").resolve("TEST-" + (n++) + ".xml"), suite.strip());
            }
        }
        if (catalog != null && regression != null) {
            Files.writeString(output.resolve("reports").resolve("TEST-catalog.xml"), catalog);
        }
        return new Run(false, null, console);
    }
}
