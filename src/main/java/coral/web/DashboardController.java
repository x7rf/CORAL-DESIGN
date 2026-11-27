package coral.web;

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

    public DashboardController(RepairCycleRepository cycles, HealthObservations health, DeploymentControl deployment,
                               WorkQueue work, CoralProperties properties, Clock clock) {
        this.cycles = cycles;
        this.health = health;
        this.deployment = deployment;
        this.work = work;
        this.properties = properties;
        this.clock = clock;
    }

    @GetMapping("/")
    String overview(Model model) {
        model.addAttribute("now", clock.instant());
        model.addAttribute("health", health.latest().orElse(null));
        model.addAttribute("checkInterval", properties.healthCheckInterval());
        model.addAttribute("queueLength", work.deploymentQueue().size());
        model.addAttribute("totalCycles", cycles.count());
        model.addAttribute("nextAction", cycles.oldestAwaitingApproval().orElse(null));
        model.addAttribute("attention", cycles.needsAttention(clock.instant().minus(GlobalModel.ATTENTION_WINDOW)));
        model.addAttribute("active", cycles.withStatus(ACTIVE));
        return "overview";
    }

    @PostMapping("/deployment/pause")
    String pause(Principal principal) {
        deployment.pause(principal.getName());
        return "redirect:/";
    }

    @PostMapping("/deployment/resume")
    String resume(Principal principal) {
        deployment.resume(principal.getName());
        return "redirect:/";
    }
}
