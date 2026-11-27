package coral.web;

import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import jakarta.servlet.http.HttpServletResponse;

import coral.config.CoralProperties;
import coral.deployment.DeploymentEvents;
import coral.detection.EvidenceRepository;
import coral.detection.EvidenceRepository.Evidence;
import coral.detection.TargetProperties;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.LifecycleException;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.PatchReviewRepository;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.RepairCycleRepository;
import coral.lifecycle.StatusChange;
import coral.repair.Diagnoses;
import coral.repair.Patches;
import coral.sandbox.ValidationRuns;
import coral.worker.WorkQueue;

/** Repair Cycles (FR-24) and Cycle History (FR-25), with the FR-14 approve and reject actions. */
@Controller
public class CycleController {

    private static final Map<String, List<CycleStatus>> FILTERS = Map.of(
            "active", DashboardController.ACTIVE,
            "healed", List.of(CycleStatus.HEALED));

    private final RepairCycleRepository cycles;
    private final LifecycleService lifecycle;
    private final PatchReviewRepository reviews;
    private final Patches patches;
    private final DeploymentEvents deployments;
    private final WorkQueue work;
    private final Display display;
    private final Clock clock;
    private final EvidenceRepository evidence;
    private final TargetProperties target;
    private final CoralProperties properties;
    private final Diagnoses diagnoses;
    private final ValidationRuns runs;

    public CycleController(RepairCycleRepository cycles, LifecycleService lifecycle, PatchReviewRepository reviews,
                           Patches patches, DeploymentEvents deployments, WorkQueue work, Display display, Clock clock,
                           EvidenceRepository evidence, TargetProperties target, CoralProperties properties,
                           Diagnoses diagnoses, ValidationRuns runs) {
        this.cycles = cycles;
        this.lifecycle = lifecycle;
        this.reviews = reviews;
        this.patches = patches;
        this.deployments = deployments;
        this.work = work;
        this.display = display;
        this.clock = clock;
        this.evidence = evidence;
        this.target = target;
        this.properties = properties;
        this.diagnoses = diagnoses;
        this.runs = runs;
    }

    static final int EVIDENCE_SHOWN = 100;

    @GetMapping("/cycles")
    String list(@RequestParam(defaultValue = "all") String filter, Model model) {
        List<RepairCycle> all = cycles.all();
        List<RepairCycle> attention = cycles.needsAttention(clock.instant().minus(GlobalModel.ATTENTION_WINDOW));
        List<RepairCycle> shown = switch (filter) {
            case "attention" -> attention;
            case "active", "healed" -> all.stream().filter(c -> FILTERS.get(filter).contains(c.status())).toList();
            default -> all;
        };
        model.addAttribute("filter", FILTERS.containsKey(filter) || "attention".equals(filter) ? filter : "all");
        model.addAttribute("cycles", shown);
        model.addAttribute("total", all.size());
        model.addAttribute("attentionTotal", attention.size());
        model.addAttribute("activeTotal", all.stream().filter(c -> DashboardController.ACTIVE.contains(c.status())).count());
        model.addAttribute("healedTotal", all.stream().filter(c -> c.status() == CycleStatus.HEALED).count());
        return "cycles/list";
    }

    @GetMapping("/cycles/{id}")
    String detail(@PathVariable long id, Model model, HttpServletResponse response) {
        RepairCycle cycle = cycles.find(id).orElse(null);
        if (cycle == null) {
            response.setStatus(HttpStatus.NOT_FOUND.value());
            model.addAttribute("missingId", id);
            return "cycles/not-found";
        }
        List<StatusChange> history = cycles.history(id);
        var patch = patches.latestFor(id).orElse(null);
        List<WorkQueue.WorkItem> queue = work.deploymentQueue();
        int position = 0;
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).cycleId() == id) position = i + 1;
        }
        model.addAttribute("cycle", cycle);
        model.addAttribute("history", history);
        model.addAttribute("steps", Stepper.build(cycle, history, display));
        model.addAttribute("patch", patch);
        model.addAttribute("patchEvents", patch == null ? List.of() : patches.eventsFor(patch.id()));
        model.addAttribute("review", patch == null ? null : reviews.forPatch(patch.id()).orElse(null));
        model.addAttribute("queuePosition", position);
        model.addAttribute("deploymentEvents", deployments.forCycle(id));
        addEvidence(model, history, evidence.forCycle(id));
        model.addAttribute("diagnosis", diagnoses.latestFor(id).orElse(null));
        model.addAttribute("runs", runRows(runs.forCycle(id)));
        return "cycles/detail";
    }

    /** FR-25 evidence lines and the first stack trace, plus the NFR-02 detection time when the cycle came from a log entry. */
    private void addEvidence(Model model, List<StatusChange> history, List<Evidence> rows) {
        model.addAttribute("evidenceTotal", rows.size());
        model.addAttribute("evidence", rows.size() > EVIDENCE_SHOWN ? rows.subList(rows.size() - EVIDENCE_SHOWN, rows.size()) : rows);
        model.addAttribute("firstEvidence", rows.isEmpty() ? null : rows.getFirst());
        model.addAttribute("lastEvidence", rows.isEmpty() ? null : rows.getLast());
        Evidence traced = rows.stream().filter(e -> e.stackTrace() != null).findFirst().orElse(null);
        model.addAttribute("trace", traced == null ? null : EvidenceView.frames(traced.stackTrace(), target.appPackage()));
        model.addAttribute("fullTrace", traced == null ? null : List.of(traced.stackTrace().split("\n")));
        StatusChange opened = history.isEmpty() ? null : history.getLast();
        Duration latency = rows.isEmpty() || opened == null || opened.fromStatus() != null ? null
                : Duration.between(rows.getFirst().loggedAt(), opened.changedAt());
        // A negative value can only come from clock differences between containers; show it as zero.
        model.addAttribute("detectionLatency", latency != null && latency.isNegative() ? Duration.ZERO : latency);
        model.addAttribute("healthCheckInterval", properties.healthCheckInterval());
    }

    /** A validator run with its label: "Baseline", or "Attempt n" in the order candidates were validated. */
    public record RunRow(String label, ValidationRuns.Run run) {
    }

    static List<RunRow> runRows(List<ValidationRuns.Run> all) {
        List<RunRow> rows = new java.util.ArrayList<>();
        int attempt = 0;
        for (ValidationRuns.Run run : all) {
            rows.add(new RunRow(run.patchId() == null ? "Baseline" : "Attempt " + (++attempt), run));
        }
        return rows;
    }

    @PostMapping("/cycles/{id}/approve")
    String approve(@PathVariable long id, Principal principal, RedirectAttributes redirect) {
        try {
            lifecycle.approve(id, principal.getName());
            redirect.addFlashAttribute("notice", "Approved. The patch is queued for deployment.");
        } catch (LifecycleException e) {
            redirect.addFlashAttribute("decisionError", e.getMessage());
        }
        return "redirect:/cycles/" + id;
    }

    @PostMapping("/cycles/{id}/reject")
    String reject(@PathVariable long id, @RequestParam(defaultValue = "") String reason, Principal principal,
                  RedirectAttributes redirect) {
        try {
            lifecycle.reject(id, principal.getName(), reason);
            redirect.addFlashAttribute("notice", "Rejected. The cycle is now Unresolved.");
        } catch (LifecycleException e) {
            redirect.addFlashAttribute("decisionError", e.getMessage());
            redirect.addFlashAttribute("reason", reason);
        }
        return "redirect:/cycles/" + id;
    }
}
