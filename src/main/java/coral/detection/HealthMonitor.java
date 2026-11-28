package coral.detection;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks the target's health endpoint every health-check interval and records the time and outcome (FR-02).
 * OK means HTTP 200 with {"status":"UP"} within the health timeout (D-08). Anything else, including no reply,
 * is a failed check. A failed check opens no cycle (D-08); the results feed the dashboard and, later, observation.
 */
@Component
public class HealthMonitor {

    public record Outcome(boolean ok, String detail) {
    }

    private static final Logger log = LoggerFactory.getLogger(HealthMonitor.class);

    private final HealthObservations observations;
    private final URI url;
    private final Duration timeout;
    private final HttpClient http;
    private Boolean lastOk;

    public HealthMonitor(TargetProperties target, HealthObservations observations) {
        this.observations = observations;
        this.url = target.healthUrl();
        this.timeout = target.healthTimeout();
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** One check: probe, record, and log only when the state changes. Never throws, so the schedule keeps running. */
    public synchronized Outcome check() {
        // Recorded at the time the check was sent, so a slow reply is never dated after a later event (D-10).
        java.time.Instant sent = observations.now();
        Outcome outcome = probe();
        try {
            observations.record(sent, outcome.ok(), outcome.detail());
        } catch (RuntimeException e) {
            log.error("Could not record the health check result", e);
        }
        if (lastOk == null || lastOk != outcome.ok()) {
            if (outcome.ok()) {
                log.info("Target health {}: {}", url, outcome.detail());
            } else {
                log.warn("Target health check FAILED {}: {}", url, outcome.detail());
            }
            lastOk = outcome.ok();
        }
        return outcome;
    }

    /** One probe without recording it, for the deployer's own checks. */
    public Outcome probe() {
        HttpRequest request = HttpRequest.newBuilder(url).timeout(timeout).header("Accept", "application/json").GET().build();
        CompletableFuture<HttpResponse<String>> pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            HttpResponse<String> response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) {
                return new Outcome(false, "non-OK (" + response.statusCode() + ")");
            }
            String status = status(response.body());
            return "UP".equals(status) ? new Outcome(true, "OK (200, status UP)")
                    : new Outcome(false, "non-OK (200, status " + (status == null ? "missing" : status) + ")");
        } catch (TimeoutException e) {
            pending.cancel(true);
            return noReply("timed out after " + timeout.toMillis() + " ms");
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            return noReply("interrupted");
        } catch (ExecutionException e) {
            return noReply(reason(e.getCause()));
        }
    }

    private static Outcome noReply(String reason) {
        return new Outcome(false, "no reply (" + reason + ")");
    }

    private String reason(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpTimeoutException) return "timed out after " + timeout.toMillis() + " ms";
            if (t instanceof ConnectException) return "connection refused";
            if (t instanceof UnknownHostException) return "unknown host " + url.getHost();
        }
        if (error instanceof IOException && error.getMessage() != null) {
            return error.getClass().getSimpleName() + ": " + error.getMessage();
        }
        return error == null ? "unknown error" : error.getClass().getSimpleName();
    }

    private static String status(String body) {
        try {
            JsonNode status = JsonMapper.shared().readTree(body).get("status");
            return status != null && status.isString() ? status.stringValue() : null;
        } catch (JacksonException e) {
            return null;
        }
    }
}
