package coral.web;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import coral.config.CoralProperties;
import coral.deployment.DeploymentControl;
import coral.detection.HealthObservations;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.PatchReviewRepository;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.repair.Patches;

/**
 * Small read-only JSON for live updates (docs/design.md §8.2), polled by coral.js once per health-check interval.
 * Every answer carries {@code observedAt}, the server's time when it read the records, so the page can tell healthy,
 * stale and unavailable data apart without trusting the browser's clock. Nothing here changes any record.
 */
@RestController
public class LiveController {

    private final RepairCycleRepository cycles;
    private final HealthObservations health;
    private final DeploymentControl deployment;
    private final Patches patches;
    private final PatchReviewRepository reviews;
    private final ReleaseView releases;
    private final CoralProperties properties;
    private final Display display;
    private final Clock clock;

    public LiveController(RepairCycleRepository cycles, HealthObservations health, DeploymentControl deployment, Patches patches,
                          PatchReviewRepository reviews, ReleaseView releases, CoralProperties properties, Display display,
                          Clock clock) {
        this.cycles = cycles;
        this.health = health;
        this.deployment = deployment;
        this.patches = patches;
        this.reviews = reviews;
        this.releases = releases;
        this.properties = properties;
        this.display = display;
        this.clock = clock;
    }

    /** Health, pause and counts for every page's freshness line, the Overview and the cycle list. */
    @GetMapping(value = "/status", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, Object>> status() {
        Instant now = clock.instant();
        Map<String, Object> body = common(now);
        body.put("attentionCount", cycles.needsAttention(now.minus(GlobalModel.ATTENTION_WINDOW)).size());
        body.put("awaitingCount", cycles.withStatus(java.util.List.of(CycleStatus.AWAITING_APPROVAL)).size());
        body.put("activeCount", cycles.withStatus(DashboardController.ACTIVE).size());
        body.put("activity", cycles.activityToken());
        return json(body);
    }

    /** One cycle's status and patch, so an open review can tell that it is out of date. */
    @GetMapping(value = "/cycles/{id}/status", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, Object>> cycle(@PathVariable long id) {
        RepairCycle cycle = cycles.find(id).orElse(null);
        if (cycle == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
        }
        Instant now = clock.instant();
        Map<String, Object> body = common(now);
        Display.Chip chip = display.status(cycle.status());
        body.put("id", cycle.id());
        body.put("status", cycle.status().name());
        body.put("statusLabel", chip.label());
        body.put("statusTone", chip.tone());
        body.put("updatedAt", cycle.updatedAt().toString());
        body.put("updatedText", display.when(cycle.updatedAt()));
        var patch = patches.latestFor(id).orElse(null);
        body.put("patchId", patch == null ? null : patch.id());
        body.put("attemptNo", patch == null ? null : patch.attemptNo());
        var review = patch == null ? null : reviews.forPatch(patch.id()).orElse(null);
        body.put("decision", review == null ? null : review.decision().name());
        body.put("decidedBy", review == null ? null : review.reviewedBy());
        body.put("queuePosition", releases.queuePositions().getOrDefault(id, 0));
        body.put("rollbackUnverified", releases.unverifiedRollbacks().contains(id));
        body.put("activity", cycles.activityToken());
        return json(body);
    }

    private Map<String, Object> common(Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("observedAt", now.toString());
        body.put("observedText", display.time(now));
        body.put("intervalSeconds", properties.healthCheckInterval().toSeconds());
        HealthView h = HealthView.of(health.recent(30), now, properties.healthCheckInterval());
        Map<String, Object> hv = new LinkedHashMap<>();
        hv.put("state", h.state());
        hv.put("label", h.label());
        hv.put("tone", h.tone());
        hv.put("icon", h.icon());
        hv.put("checkedAt", h.checkedAt() == null ? null : h.checkedAt().toString());
        hv.put("checkedText", h.checkedAt() == null ? null : display.when(h.checkedAt()));
        hv.put("ageText", h.checkedAt() == null ? null : display.ago(h.checkedAt(), now));
        hv.put("detail", h.detail());
        hv.put("failedInARow", h.failedInARow());
        hv.put("recent", h.recent());
        hv.put("recentOk", h.recentOk());
        body.put("health", hv);
        DeploymentControl.State state = deployment.state();
        body.put("paused", state.paused());
        body.put("pausedBy", state.changedBy());
        body.put("pausedAtText", display.when(state.changedAt()));
        return body;
    }

    private static ResponseEntity<Map<String, Object>> json(Map<String, Object> body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
