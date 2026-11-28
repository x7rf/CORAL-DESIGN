package coral.deployment;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import coral.detection.HealthMonitor;
import coral.detection.TargetProperties;
import coral.sandbox.DockerValidator;
import coral.sandbox.SandboxProperties;
import coral.worker.StageFailure;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The bank's container, found by its Docker label (coral.target=bank in compose.yaml). A deployment stops the
 * container, copies the new jar and its release id into it with {@code docker cp}, and starts it again; the bank's
 * PostgreSQL database is a separate service with its own volume, so the synthetic data survives. Recreating the
 * container from its image returns it to the image's release, which CORAL sees on /version because it never caches it.
 */
@Component
public class DockerBank implements BankRuntime {

    private static final Logger log = LoggerFactory.getLogger(DockerBank.class);
    private static final Duration STEP = Duration.ofSeconds(60);

    private final SandboxProperties sandbox;
    private final DeploymentProperties properties;
    private final HealthMonitor health;
    private final URI versionUrl;
    private final Duration timeout;
    private final HttpClient http;
    private volatile int restartsAtStart = -1;

    public DockerBank(SandboxProperties sandbox, DeploymentProperties properties, TargetProperties target, HealthMonitor health) {
        this.sandbox = sandbox;
        this.properties = properties;
        this.health = health;
        this.versionUrl = properties.versionUrl(target.healthUrl());
        this.timeout = target.healthTimeout();
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(timeout)
                .proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public Optional<BankVersion> version() {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(versionUrl).timeout(timeout)
                    .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode json = JsonMapper.shared().readTree(response.body());
            JsonNode version = json.get("version");
            JsonNode jar = json.get("jarSha256");
            if (version == null || !version.isString()) {
                return Optional.empty();
            }
            return Optional.of(new BankVersion(version.stringValue(), jar != null && jar.isString() ? jar.stringValue() : null));
        } catch (IOException | JacksonException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    @Override
    public boolean healthy() {
        return health.probe().ok();
    }

    @Override
    public void copyRunningJar(Path target) {
        docker("copy the running jar out of the bank", "cp", container() + ":" + properties.jarPath(), target.toString());
    }

    @Override
    public void install(Path jar, String release) {
        String id = container();
        docker("stop the bank", "stop", "--time", "20", id);
        Path releaseFile = null;
        try {
            releaseFile = Files.createTempFile("coral-release", ".txt");
            Files.writeString(releaseFile, release + "\n", StandardCharsets.UTF_8);
            ReleaseStore.readableByAll(releaseFile);
            docker("copy the jar into the bank", "cp", jar.toString(), id + ":" + properties.jarPath());
            docker("copy the release id into the bank", "cp", releaseFile.toString(), id + ":" + properties.releasePath());
        } catch (IOException e) {
            throw new StageFailure("could not write the release id file: " + e.getMessage(), e);
        } finally {
            if (releaseFile != null) {
                try {
                    Files.deleteIfExists(releaseFile);
                } catch (IOException ignored) {
                    // a leftover temp file is harmless
                }
            }
        }
    }

    @Override
    public void start() {
        String id = container();
        restartsAtStart = restartCount(id);
        docker("start the bank", "start", id);
    }

    @Override
    public Optional<String> stopped() {
        String id;
        try {
            id = container();
        } catch (StageFailure e) {
            return Optional.of(e.getMessage());
        }
        DockerValidator.Result state = run("inspect", "--format", "{{.State.Status}} {{.State.ExitCode}} {{.RestartCount}}", id);
        if (state.exit() != 0) {
            return Optional.of("cannot inspect the bank's container: " + state.output().strip());
        }
        String[] parts = state.output().strip().split(" ");
        if (parts.length < 3) {
            return Optional.empty();
        }
        String status = parts[0];
        int restarts = Integer.parseInt(parts[2]);
        if (status.equals("exited") || status.equals("dead")) {
            return Optional.of("the bank's container " + status + " with code " + parts[1]);
        }
        if (restartsAtStart >= 0 && restarts > restartsAtStart) {
            return Optional.of("the bank's container restarted " + (restarts - restartsAtStart) + " time(s) after the start");
        }
        return Optional.empty();
    }

    /** The one container with the bank's label. */
    private String container() {
        DockerValidator.Result found = run("ps", "--all", "--quiet", "--filter", "label=" + properties.bankLabel());
        if (found.exit() != 0) {
            throw new StageFailure("cannot list the bank's container: " + found.output().strip());
        }
        List<String> ids = found.output().lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
        if (ids.size() != 1) {
            throw new StageFailure("expected one container labelled " + properties.bankLabel() + ", found " + ids.size());
        }
        return ids.getFirst();
    }

    private int restartCount(String id) {
        DockerValidator.Result count = run("inspect", "--format", "{{.RestartCount}}", id);
        try {
            return count.exit() == 0 ? Integer.parseInt(count.output().strip()) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void docker(String what, String... args) {
        DockerValidator.Result result = run(args);
        if (result.exit() != 0) {
            throw new StageFailure("could not " + what + ": " + (result.timedOut() ? "timed out" : result.output().strip()));
        }
        log.debug("docker {}: ok", args[0]);
    }

    private DockerValidator.Result run(String... args) {
        List<String> command = new ArrayList<>();
        command.add(sandbox.docker());
        command.addAll(List.of(args));
        return DockerValidator.run(command, STEP);
    }
}
