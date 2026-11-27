package coral.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Docker command line CORAL uses, checked against a fake `docker` script that records its arguments. */
class DockerValidatorTest {

    @Test
    void aContainerIsIsolatedAndAlwaysRemoved(@TempDir Path dir) throws IOException {
        Path log = dir.resolve("docker.log");
        DockerValidator validator = new DockerValidator(properties(fakeDocker(dir, log, "0")));

        Validator.Run run = validator.run(job(dir), Duration.ofSeconds(20));

        assertThat(run.timedOut()).isFalse();
        assertThat(run.error()).isNull();
        List<String> calls = Files.readAllLines(log);
        assertThat(calls).hasSize(5);
        assertThat(calls.get(0)).startsWith("create --name coral-validate-").contains(
                "--network none", "--memory 1536m --memory-swap 1536m", "--cpus 2", "--pids-limit 512", "--cap-drop ALL",
                "--security-opt no-new-privileges").endsWith("coral-validator:local");
        assertThat(calls.get(0)).doesNotContain(" -v ", "--volume", "--mount", "--env", " -e ", "docker.sock");
        assertThat(calls.get(1)).startsWith("cp ").endsWith(":/work/input");
        assertThat(calls.get(2)).startsWith("start --attach coral-validate-");
        assertThat(calls.get(3)).startsWith("cp coral-validate-").contains(":/work/output/.");
        assertThat(calls.get(4)).startsWith("rm --force --volumes coral-validate-");
    }

    @Test
    void aRunPastTheTimeLimitIsStoppedAndRemoved(@TempDir Path dir) throws IOException {
        Path log = dir.resolve("docker.log");
        DockerValidator validator = new DockerValidator(properties(fakeDocker(dir, log, "30")));
        long start = System.nanoTime();

        Validator.Run run = validator.run(job(dir), Duration.ofMillis(500));

        assertThat(run.timedOut()).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(Files.readAllLines(log).getLast()).startsWith("rm --force --volumes coral-validate-");
    }

    @Test
    void aMissingDockerIsAnErrorNotACrash(@TempDir Path dir) throws IOException {
        DockerValidator validator = new DockerValidator(properties(dir.resolve("no-such-docker").toString()));
        Validator.Run run = validator.run(job(dir), Duration.ofSeconds(5));
        assertThat(run.error()).startsWith("could not create the validator container: could not run");
    }

    private static SandboxProperties properties(String docker) {
        return new SandboxProperties(null, null, null, null, null, null, docker);
    }

    private static Path job(Path dir) throws IOException {
        Path job = dir.resolve("job");
        Files.createDirectories(job.resolve("input"));
        Files.createDirectories(job.resolve("output"));
        return job;
    }

    /** A stand-in for the docker CLI: logs its arguments; `start` sleeps for the given seconds. */
    private static String fakeDocker(Path dir, Path log, String startSeconds) throws IOException {
        Path script = dir.resolve("docker");
        Files.writeString(script, "#!/bin/sh\necho \"$@\" >> '" + log + "'\n"
                + "if [ \"$1\" = start ]; then sleep " + startSeconds + "; fi\nexit 0\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        return script.toString();
    }
}
