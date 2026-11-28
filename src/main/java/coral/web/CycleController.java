package coral.web;

import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import coral.config.CoralProperties;
import coral.deployment.DeploymentControl;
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
import coral.repair.Patches.Patch;
import coral.sandbox.ValidationRuns;
import jakarta.servlet.http.HttpServletResponse;

/** Repair Cycles (FR-24) and Cycle History (FR-25), with the FR-14 approve and reject actions. */
@Controller
public class CycleController {

    private static final Map<String, List<CycleStatus>> FILTERS = Map.of(
            "active", DashboardController.ACTIVE,
            "healed", List.of(CycleStatus.HEALED));
    static final Set<String> FILTER_NAMES = Set.of("all", "attention", "active", "healed");

    private final RepairCycleRepository cycles;
    private final LifecycleService lifecycle;
    private final PatchReviewRepository reviews;
    private final Patches patches;
    private final Display display;
    private final Clock clock;
    private final EvidenceRepository evidence;
    private final TargetProperties target;
    private final CoralProperties properties;
    private final Diagnoses diagnoses;
    private final ValidationRuns runs;
    private final ReleaseView releases;
    private final DeploymentControl deployment;

    public CycleController(RepairCycleRepository cycles, LifecycleService lifecycle, PatchReviewRepository reviews,
                           Patches patches, Display display, Clock clock, EvidenceRepository evidence, TargetProperties target,
                           CoralProperties properties, Diagnoses diagnoses, ValidationRuns runs, ReleaseView releases,
                           DeploymentControl deployment) {
        this.cycles = cycles;
        this.lifecycle = lifecycle;
        this.reviews = reviews;
        this.patches = patches;
        this.display = display;
        this.clock = clock;
        this.evidence = evidence;
        this.target = target;
        this.properties = properties;
        this.diagnoses = diagnoses;
        this.runs = runs;
        this.releases = releases;
        this.deployment = deployment;
    }

    static final int EVIDENCE_SHOWN = 100;

    /** The list filter to return to; anything unknown means all cycles. */
    static String filterName(String filter) {
        return filter != null && FILTER_NAMES.contains(filter) ? filter : "all";
    }

    @GetMapping("/cycles")
    String list(@RequestParam(defaultValue = "all") String filter, Model model) {
        List<RepairCycle> all = cycles.all();
        List<RepairCycle> attention = cycles.needsAttention(clock.instant().minus(GlobalModel.ATTENTION_WINDOW));
        String name = filterName(filter);
        List<RepairCycle> shown = switch (name) {
            case "attention" -> attention;
            case "active", "healed" -> all.stream().filter(c -> FILTERS.get(name).contains(c.status())).toList();
            default -> all;
        };
        model.addAttribute("filter", name);
        model.addAttribute("pageTitle", switch (name) {
            case "attention" -> "Cycles that need attention";
            case "active" -> "Active repair cycles";
            case "healed" -> "Healed cycles";
            default -> "All repair cycles";
        });
        model.addAttribute("cycles", shown);
        model.addAttribute("total", all.size());
        model.addAttribute("attentionTotal", attention.size());
        model.addAttribute("activeTotal", all.stream().filter(c -> DashboardController.ACTIVE.contains(c.status())).count());
        model.addAttribute("healedTotal", all.stream().filter(c -> c.status() == CycleStatus.HEALED).count());
        model.addAttribute("queued", releases.queuePositions());
        model.addAttribute("unverified", releases.unverifiedRollbacks());
        model.addAttribute("now", clock.instant());
        model.addAttribute("activity", cycles.activityToken());
        return "cycles/list";
    }

    @GetMapping("/cycles/{id}")
    String detail(@PathVariable long id, @RequestParam(required = false) String from, Model model, HttpServletResponse response) {
        String back = filterName(from);
        model.addAttribute("from", back);
        RepairCycle cycle = cycles.find(id).orElse(null);
        if (cycle == null) {
            response.setStatus(HttpStatus.NOT_FOUND.value());
            model.addAttribute("missingId", id);
            return "cycles/not-found";
        }
        Instant now = clock.instant();
        List<StatusChange> history = cycles.history(id);
        List<Patch> attempts = patches.forCycle(id);
        Patch patch = attempts.isEmpty() ? null : attempts.getLast();
        List<ValidationRuns.Run> allRuns = runs.forCycle(id);
        ValidationRuns.Run patchRun = patch == null ? null : runs.forPatch(patch.id()).orElse(null);
        ValidationRuns.Run baseline = allRuns.stream().filter(r -> r.patchId() == null).reduce((a, b) -> b).orElse(null);
        var review = patch == null ? null : reviews.forPatch(patch.id()).orElse(null);
        int position = releases.queuePositions().getOrDefault(id, 0);
        ReleaseView.CycleRelease release = releases.forCycle(id);
        List<Evidence> rows = evidence.forCycle(id);
        var diagnosis = diagnoses.latestFor(id).orElse(null);
        List<DiffView.FileDiff> files = patch == null ? List.of() : DiffView.parse(patch.diff());
        DeploymentControl.State pause = deployment.state();

        model.addAttribute("cycle", cycle);
        model.addAttribute("now", now);
        model.addAttribute("history", history);
        model.addAttribute("steps", Stepper.build(cycle, history, display));
        model.addAttribute("patch", patch);
        model.addAttribute("files", files);
        model.addAttribute("earlier", earlierAttempts(attempts, allRuns));
        model.addAttribute("patchEvents", patch == null ? List.of() : patches.eventsFor(patch.id()));
        model.addAttribute("review", review);
        model.addAttribute("queuePosition", position);
        model.addAttribute("nextQueuePosition", releases.queuePositions().size() + 1);
        model.addAttribute("release", release);
        model.addAttribute("running", releases.running());
        model.addAttribute("observationPeriod", properties.observationPeriod());
        model.addAttribute("diagnosis", diagnosis);
        model.addAttribute("runs", runRows(allRuns));
        model.addAttribute("reviewModel", CycleReview.build(cycle, rows, diagnosis, patch, files, patchRun, baseline, review,
                position, release, pause, history, display, now));
        model.addAttribute("activity", cycles.activityToken());
        addEvidence(model, history, rows);
        return "cycles/detail";
    }

    /** An earlier attempt with how the validator judged it, newest first. */
    public record EarlierAttempt(Patch patch, ValidationRuns.Run run) {
    }

    private static List<EarlierAttempt> earlierAttempts(List<Patch> attempts, List<ValidationRuns.Run> allRuns) {
        List<EarlierAttempt> earlier = new ArrayList<>();
        for (int i = attempts.size() - 2; i >= 0; i--) {
            Patch p = attempts.get(i);
            ValidationRuns.Run run = allRuns.stream().filter(r -> r.patchId() != null && r.patchId() == p.id())
                    .reduce((a, b) -> b).orElse(null);
            earlier.add(new EarlierAttempt(p, run));
        }
        return earlier;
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

    /** A validator run with its label: "Baseline", "Attempt n", or a re-validation of a queued patch (D-03). */
    public record RunRow(String label, ValidationRuns.Run run) {
    }

    static List<RunRow> runRows(List<ValidationRuns.Run> all) {
        List<RunRow> rows = new ArrayList<>();
        int attempt = 0;
        Long lastPatch = null;
        for (ValidationRuns.Run run : all) {
            if (run.patchId() == null) {
                rows.add(new RunRow("Baseline", run));
            } else if (run.patchId().equals(lastPatch)) {
                rows.add(new RunRow("Attempt " + attempt + ", re-validated", run));
            } else {
                rows.add(new RunRow("Attempt " + (++attempt), run));
                lastPatch = run.patchId();
            }
        }
        return rows;
    }

    private static String back(long id, String from) {
        String name = filterName(from);
        return "redirect:/cycles/" + id + ("all".equals(name) ? "" : "?from=" + name);
    }

    /** FR-14 approve, bound to the patch the page showed. A repeated click finds the approval already recorded. */
    @PostMapping("/cycles/{id}/approve")
    String approve(@PathVariable long id, @RequestParam(required = false) Long patchId, @RequestParam(required = false) String from,
                   Principal principal, RedirectAttributes redirect) {
        try {
            if (patchId == null) {
                throw new LifecycleException.Refused("The form did not say which patch you reviewed. Reload the page.");
            }
            LifecycleService.ReviewOutcome outcome = lifecycle.approve(id, patchId, principal.getName());
            redirect.addFlashAttribute("notice", outcome.recorded() ? "Approved. The patch is queued for deployment."
                    : "Already approved by " + outcome.review().reviewedBy() + "; nothing changed.");
        } catch (LifecycleException e) {
            redirect.addFlashAttribute("decisionError", e.getMessage());
        }
        return back(id, from);
    }

    /** FR-14 reject with a required reason, bound to the patch the page showed. A refused reason is kept for the form. */
    @PostMapping("/cycles/{id}/reject")
    String reject(@PathVariable long id, @RequestParam(required = false) Long patchId,
                  @RequestParam(defaultValue = "") String reason, @RequestParam(required = false) String from,
                  Principal principal, RedirectAttributes redirect) {
        try {
            if (patchId == null) {
                throw new LifecycleException.Refused("The form did not say which patch you reviewed. Reload the page.");
            }
            LifecycleService.ReviewOutcome outcome = lifecycle.reject(id, patchId, principal.getName(), reason);
            redirect.addFlashAttribute("notice", outcome.recorded() ? "Rejected. The cycle is now Unresolved."
                    : "Already rejected by " + outcome.review().reviewedBy() + "; nothing changed.");
        } catch (LifecycleException e) {
            redirect.addFlashAttribute("decisionError", e.getMessage());
            redirect.addFlashAttribute("reason", reason);
        }
        return back(id, from);
    }
}
