package coral.sandbox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import coral.deployment.ReleaseStore;

/**
 * The release a passing candidate produced (D-11): the patched source the validator built, and the runnable jar built
 * from it before any candidate code ran. The harness prints the source's release id and the jar's SHA-256 on its
 * console before the tests start; this class checks that the copied-out source and jar still match those values, so
 * code that ran during the tests cannot swap the artifact that gets deployed.
 */
public final class ReleaseArtifacts {

    /** A verified release candidate in a job's output folder. */
    public record Candidate(String revision, String jarSha256, Path jar, Path source) {
    }

    /** The release could not be verified; the candidate is rejected with this reason. */
    static final class Unverified extends Exception {
        Unverified(String message) {
            super(message);
        }
    }

    private static final Pattern REVISION = Pattern.compile("src-[0-9a-f]{12}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");

    private ReleaseArtifacts() {
    }

    static Candidate verify(Path output, Properties summary, String console) throws Unverified {
        String revision = summary.getProperty("release_revision", "");
        String sha = summary.getProperty("release_jar_sha256", "");
        if (!REVISION.matcher(revision).matches() || !SHA.matcher(sha).matches()) {
            throw new Unverified("the validator reported no release id or jar checksum");
        }
        String printedRevision = firstValue(console, "RELEASE_REVISION");
        String printedSha = firstValue(console, "RELEASE_JAR_SHA256");
        if (!revision.equals(printedRevision) || !sha.equals(printedSha)) {
            throw new Unverified("the release id or jar checksum changed after the build (printed "
                    + printedRevision + " / " + printedSha + ")");
        }
        Path jar = output.resolve("release").resolve("bank.jar");
        Path source = output.resolve("release").resolve("source");
        if (!Files.isRegularFile(jar) || !Files.isRegularFile(source.resolve("pom.xml"))) {
            throw new Unverified("the release jar or source is missing from the validator's output");
        }
        String actualSha = ReleaseStore.sha256(jar);
        if (!actualSha.equals(sha)) {
            throw new Unverified("the release jar's SHA-256 is " + actualSha + ", not the " + sha + " the build printed");
        }
        String actualRevision = TargetSource.revisionOf(source);
        if (!actualRevision.equals(revision)) {
            throw new Unverified("the release source is " + actualRevision + ", not the " + revision + " the build printed");
        }
        return new Candidate(revision, sha, jar, source);
    }

    /** The first "KEY=value" line on the console: printed by the harness before any candidate code ran. */
    static String firstValue(String console, String key) {
        if (console == null) {
            return null;
        }
        Matcher m = Pattern.compile("(?m)^" + key + "=(\\S+)\\s*$").matcher(console);
        return m.find() ? m.group(1) : null;
    }
}
