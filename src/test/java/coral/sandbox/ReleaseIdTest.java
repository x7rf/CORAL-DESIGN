package coral.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import coral.deployment.ReleaseStore;

/**
 * D-11: one release id for one source. bank/release-id.sh (run when the bank image is built and by the validator for
 * each candidate) and TargetSource.revisionOf (CORAL) must agree, and a copied-out release must match what was printed.
 */
class ReleaseIdTest {

    @TempDir Path dir;

    @Test
    void theShellScriptAndCoralComputeTheSameReleaseId() throws Exception {
        Process process = new ProcessBuilder("bash", "bank/release-id.sh", "bank").redirectErrorStream(true).start();
        String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertThat(process.waitFor()).isZero();
        assertThat(printed).matches("src-[0-9a-f]{12}").isEqualTo(TargetSource.revisionOf(Path.of("bank")));
    }

    @Test
    void aChangedSourceFileChangesTheIdButBuildOutputDoesNot() throws Exception {
        Path source = dir.resolve("source");
        Files.createDirectories(source.resolve("src/main/java/x"));
        Files.writeString(source.resolve("pom.xml"), "<project/>");
        Files.writeString(source.resolve("src/main/java/x/A.java"), "class A {}");
        String before = TargetSource.revisionOf(source);
        Files.createDirectories(source.resolve("target"));
        Files.writeString(source.resolve("target/bank.jar"), "build output");
        assertThat(TargetSource.revisionOf(source)).isEqualTo(before);
        Files.writeString(source.resolve("src/main/java/x/A.java"), "class A { int x; }");
        assertThat(TargetSource.revisionOf(source)).isNotEqualTo(before);
    }

    @Test
    void aReleaseIsVerifiedAgainstTheValuesPrintedBeforeTheTests() throws Exception {
        Path output = dir.resolve("output");
        Path source = Files.createDirectories(output.resolve("release/source/src"));
        Files.writeString(source.getParent().resolve("pom.xml"), "<project/>");
        Path jar = Files.writeString(output.resolve("release/bank.jar"), "jar");
        String revision = TargetSource.revisionOf(output.resolve("release/source"));
        String sha = ReleaseStore.sha256(jar);
        Properties summary = new Properties();
        summary.setProperty("release_revision", revision);
        summary.setProperty("release_jar_sha256", sha);
        String console = "RELEASE_REVISION=" + revision + "\nRELEASE_JAR_SHA256=" + sha + "\nlater output\n";

        assertThat(ReleaseArtifacts.verify(output, summary, console).revision()).isEqualTo(revision);

        // A line printed later (for example by candidate code during the tests) does not count: the first one does.
        String spoofed = console + "RELEASE_JAR_SHA256=" + "0".repeat(64) + "\n";
        assertThat(ReleaseArtifacts.firstValue(spoofed, "RELEASE_JAR_SHA256")).isEqualTo(sha);

        Properties changed = new Properties();
        changed.putAll(summary);
        changed.setProperty("release_jar_sha256", "0".repeat(64));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ReleaseArtifacts.verify(output, changed, console))
                .hasMessageContaining("changed after the build");
    }
}
