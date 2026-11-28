package coral.sandbox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * The isolated validator (FR-09, D-14): one short-lived container of the validator image per run, started with the
 * Docker command line. The container has no network (so it cannot reach the bank, its database or Gemini), no
 * mounts, no environment from CORAL, no Linux capabilities and limited memory, CPU and processes. Files go in and
 * out with {@code docker cp}, so no host path is shared with candidate code.
 */
@Component
public class DockerValidator implements Validator, InitializingBean {

    /** The result of one command: exit status, the end of its output, and whether it was stopped at its time limit. */
    public record Result(int exit, String output, boolean timedOut) {
    }

    private static final Logger log = LoggerFactory.getLogger(DockerValidator.class);
    private static final Duration DOCKER_STEP = Duration.ofMinutes(2);

    private final SandboxProperties properties;

    public DockerValidator(SandboxProperties properties) {
        this.properties = properties;
    }

    @Override
    public Run run(Path job, Duration timeLimit) {
        String name = "coral-validate-" + UUID.randomUUID().toString().substring(0, 12);
        try {
            Result created = docker(DOCKER_STEP, "create", "--name", name, "--label", "coral.validator=true",
                    "--network", "none", "--memory", properties.memory(), "--memory-swap", properties.memory(),
                    "--cpus", properties.cpus(), "--pids-limit", String.valueOf(properties.pids()),
                    "--cap-drop", "ALL", "--security-opt", "no-new-privileges", properties.image());
            if (created.exit() != 0) {
                return new Run(false, "could not create the validator container: " + created.output().strip(), "");
            }
            Result copiedIn = docker(DOCKER_STEP, "cp", job.resolve("input") + "/.", name + ":/work/input");
            if (copiedIn.exit() != 0) {
                return new Run(false, "could not copy the job into the validator: " + copiedIn.output().strip(), "");
            }
            Result started = docker(timeLimit, "start", "--attach", name);
            if (started.timedOut()) {
                return new Run(true, null, started.output());
            }
            Result copiedOut = docker(DOCKER_STEP, "cp", name + ":/work/output/.", job.resolve("output").toString());
            if (started.exit() != 0 || copiedOut.exit() != 0) {
                return new Run(false, "the validator stopped unexpectedly (exit " + started.exit() + "): "
                        + tail(started.output() + copiedOut.output(), 600), started.output());
            }
            return new Run(false, null, started.output());
        } finally {
            docker(DOCKER_STEP, "rm", "--force", "--volumes", name);
        }
    }

    /**
     * A validator container whose run a CORAL restart interrupted is never removed by that run, so containers with the
     * validator label are removed when CORAL starts: here, while the application is created and before the background
     * loops start, so a run started after the restart is never touched.
     */
    @Override
    public void afterPropertiesSet() {
        removeLeftovers();
    }

    void removeLeftovers() {
        Result found = docker(DOCKER_STEP, "ps", "--all", "--quiet", "--filter", "label=coral.validator=true");
        if (found.exit() != 0) {
            log.debug("Could not list leftover validator containers: {}", found.output().strip());
            return;
        }
        for (String id : found.output().lines().map(String::strip).filter(l -> !l.isEmpty()).toList()) {
            docker(DOCKER_STEP, "rm", "--force", "--volumes", id);
            log.info("Removed validator container {} left by an interrupted run", id);
        }
    }

    private Result docker(Duration timeLimit, String... args) {
        List<String> command = new ArrayList<>();
        command.add(properties.docker());
        command.addAll(List.of(args));
        return run(command, timeLimit);
    }

    /** Runs a command with a time limit; on timeout the process is killed. Output is stdout and stderr together. */
    public static Result run(List<String> command, Duration timeLimit) {
        Path output = null;
        Process process = null;
        try {
            output = Files.createTempFile("coral-command", ".log");
            process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
            boolean finished = process.waitFor(Math.max(1, timeLimit.toMillis()), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
            String text = headAndTail(Files.readString(output, StandardCharsets.UTF_8), 4_000, 16_000);
            return new Result(finished ? process.exitValue() : -1, text, !finished);
        } catch (IOException e) {
            log.warn("Could not run {}: {}", command.getFirst(), e.getMessage());
            return new Result(-1, "could not run " + command.getFirst() + ": " + e.getMessage(), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) {
                process.destroyForcibly();
            }
            return new Result(-1, "interrupted", true);
        } finally {
            if (output != null) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException ignored) {
                    // a leftover temp file is harmless
                }
            }
        }
    }

    /**
     * The start and the end of a long output. The harness prints the release id and jar checksum first, before any
     * candidate code runs, so the start is always kept however much the tests print.
     */
    static String headAndTail(String text, int head, int tail) {
        if (text.length() <= head + tail) {
            return text;
        }
        return text.substring(0, head) + "\n… (" + (text.length() - head - tail) + " characters left out)\n"
                + text.substring(text.length() - tail);
    }

    static String tail(String text, int max) {
        return text.length() <= max ? text : text.substring(text.length() - max);
    }
}
