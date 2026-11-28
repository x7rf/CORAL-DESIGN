package coral.web;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import coral.lifecycle.PatchReviewRepository;
import coral.lifecycle.RepairCycle;
import coral.repair.Patches;

import java.security.Principal;
import java.time.Clock;
import java.util.List;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import coral.config.CoralProperties;
import coral.deployment.DeploymentControl;
import coral.detection.HealthObservations;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.RepairCycleRepository;
import coral.worker.WorkQueue;

/** Overview (docs/design.md §6.3): next action, target health, deployment pause, attention and active work. */
@Controller
public class DashboardController {

    static final List<CycleStatus> ACTIVE = List.of(CycleStatus.DETECTED, CycleStatus.LOCALIZED, CycleStatus.REPAIRING,
            CycleStatus.VALIDATING, CycleStatus.DEPLOYING, CycleStatus.OBSERVING);

    private final RepairCycleRepository cycles;
    private final HealthObservations health;
    private final DeploymentControl deployment;
    private final WorkQueue work;
    private final CoralProperties properties;
    private final Clock clock;
    private final ReleaseView releases;
    private final Patches patches;
    private final PatchReviewRepository reviews;

    public DashboardController(RepairCycleRepository cycles, HealthObservations health, DeploymentControl deployment,
                               WorkQueue work, CoralProperties properties, Clock clock, ReleaseView releases, Patches patches,
                               PatchReviewRepository reviews) {
        this.cycles = cycles;
        this.health = health;
        this.deployment = deployment;
        this.work = work;
        this.properties = properties;
        this.clock = clock;
        this.releases = releases;
        this.patches = patches;
        this.reviews = reviews;
    }

    /**
     * In priority order: cycles waiting for a decision, the target's health, active repair work, automatic deployment,
     * then recent outcomes that need a look (Unresolved or Rolled Back in the last 24 h).
     */
    @GetMapping("/")
    String overview(Model model) {
        Instant now = clock.instant();
        List<RepairCycle> awaiting = cycles.withStatus(List.of(CycleStatus.AWAITING_APPROVAL)).stream()
                .sorted(Comparator.comparing(RepairCycle::updatedAt)).toList();
        Map<Long, Boolean> decided = new HashMap<>();
        for (RepairCycle c : awaiting) {
            decided.put(c.id(), patches.latestFor(c.id()).flatMap(p -> reviews.forPatch(p.id())).isPresent());
        }
        model.addAttribute("now", now);
        model.addAttribute("health", HealthView.of(health.recent(30), now, properties.healthCheckInterval()));
        model.addAttribute("checkInterval", properties.healthCheckInterval());
        model.addAttribute("queueLength", work.deploymentQueue().size());
        model.addAttribute("queued", releases.queuePositions());
        model.addAttribute("totalCycles", cycles.count());
        model.addAttribute("awaiting", awaiting.stream().filter(c -> !decided.get(c.id())).toList());
        model.addAttribute("approvedWaiting", awaiting.stream().filter(c -> decided.get(c.id())).toList());
        model.addAttribute("recent", cycles.needsAttention(now.minus(GlobalModel.ATTENTION_WINDOW)).stream()
                .filter(c -> c.status() != CycleStatus.AWAITING_APPROVAL).toList());
        model.addAttribute("active", cycles.withStatus(ACTIVE));
        model.addAttribute("unverified", releases.unverifiedRollbacks());
        model.addAttribute("activity", cycles.activityToken());
        return "overview";
    }

    @PostMapping("/deployment/pause")
    String pause(Principal principal, @RequestParam(required = false) String returnTo, RedirectAttributes flash) {
        deployment.pause(principal.getName());
        flash.addFlashAttribute("deploymentNotice", "Automatic deployment paused. Monitoring continues; ready patches wait in the queue.");
        return "redirect:" + safeReturn(returnTo);
    }

    @PostMapping("/deployment/resume")
    String resume(Principal principal, @RequestParam(required = false) String returnTo, RedirectAttributes flash) {
        deployment.resume(principal.getName());
        flash.addFlashAttribute("deploymentNotice", "Automatic deployment resumed. Queued patches deploy one at a time, in order.");
        return "redirect:" + safeReturn(returnTo);
    }

    /** Back to the page the form was on: only a path on this site, never another host. */
    static String safeReturn(String returnTo) {
        return returnTo != null && returnTo.matches("/(cycles(/\\d+)?(\\?(filter|from)=[a-z]+)?)?") ? returnTo : "/";
    }
}
