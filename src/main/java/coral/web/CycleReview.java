package coral.web;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import coral.deployment.DeploymentControl;
import coral.deployment.DeploymentEvents.DeploymentEvent;
import coral.deployment.DeploymentEvents.Kind;
import coral.detection.EvidenceRepository.Evidence;
import coral.lifecycle.CycleStatus;
import coral.lifecycle.PatchReviewRepository.Decision;
import coral.lifecycle.PatchReviewRepository.PatchReview;
import coral.lifecycle.RepairCycle;
import coral.lifecycle.StatusChange;
import coral.repair.Diagnoses.Diagnosis;
import coral.repair.Patches.Patch;
import coral.repair.ScriptedRepairModel;
import coral.sandbox.ValidationRuns.Run;

/**
 * The top of Cycle History (docs/design.md §1, §6.1): four answers — what failed, what change is proposed, whether the
 * tests passed, and what the operator needs to do — plus the validation checklist beside the decision, and who wrote
 * the diagnosis and the patch (Gemini, or a scripted test patch). Built from the stored records only.
 */
public record CycleReview(List<Answer> answers, List<Check> checks, String checksSummary, String checksTone, Author author,
                          boolean decisionRequired) {

    /** One answer card. tone is neutral, info, success, warning or danger; href points to the section with the detail. */
    public record Answer(String key, String question, String answer, String detail, String tone, String icon, String href) {
    }

    /** One validation check. state is pass, fail or skip. */
    public record Check(String label, String state, String detail) {

        public String icon() {
            return switch (state) {
                case "pass" -> "check-circle";
                case "fail" -> "x-circle";
                default -> "info-circle";
            };
        }
    }

    /** Who wrote the diagnosis and the patch: Gemini (with its model), or the reproducible test patches. */
    public record Author(boolean scripted, String model) {

        public String label() {
            return scripted ? "Scripted test patch, not Gemini" : "Written by Gemini" + (model == null ? "" : " (" + model + ")");
        }

        public String shortLabel() {
            return scripted ? "Scripted test patch" : "Gemini";
        }
    }

    private static final Pattern EXCEPTION = Pattern.compile("^([\\w$.]+?)(?::|$)");
    private static final Pattern REGRESSION_OK = Pattern.compile("^\\d+ passed, 0 failed, 0 skipped$");

    static CycleReview build(RepairCycle cycle, List<Evidence> evidence, Diagnosis diagnosis, Patch patch,
                             List<DiffView.FileDiff> files, Run patchRun, Run baseline, PatchReview review, int queuePosition,
                             ReleaseView.CycleRelease release, DeploymentControl.State deployment, List<StatusChange> history,
                             Display display, Instant now) {
        Author author = new Author(diagnosis != null && diagnosis.model() != null && diagnosis.model().equals(ScriptedRepairModel.NAME),
                diagnosis == null ? null : diagnosis.model());
        boolean decisionRequired = cycle.status() == CycleStatus.AWAITING_APPROVAL && review == null;
        Run shown = patchRun != null ? patchRun : baseline;
        List<Check> checks = checks(shown, patchRun != null, release);
        List<Answer> answers = List.of(
                whatFailed(cycle, evidence, diagnosis, display),
                proposal(cycle, patch, files, author),
                tests(patchRun, baseline, checks),
                action(cycle, review, queuePosition, release, deployment, history, display, now));
        String summary;
        String tone;
        if (shown == null) {
            summary = "Not run yet";
            tone = "neutral";
        } else if (shown.passed()) {
            summary = patchRun != null ? "All checks passed" : "Baseline passed; no patch validated yet";
            tone = "success";
        } else {
            summary = patchRun != null ? "Validation failed" : "Baseline failed";
            tone = "danger";
        }
        return new CycleReview(answers, checks, summary, tone, author, decisionRequired);
    }

    private static Answer whatFailed(RepairCycle cycle, List<Evidence> evidence, Diagnosis diagnosis, Display display) {
        Evidence first = evidence.stream().filter(e -> e.exception() != null).findFirst()
                .orElse(evidence.isEmpty() ? null : evidence.getFirst());
        String name = cycle.title();
        if (first != null && first.exception() != null) {
            Matcher m = EXCEPTION.matcher(first.exception().strip());
            if (m.find()) {
                String type = m.group(1);
                name = type.substring(type.lastIndexOf('.') + 1);
            }
        }
        String where = diagnosis != null ? diagnosis.location() + (diagnosis.sourceStart() == diagnosis.sourceEnd() ? " (line " + diagnosis.sourceStart() + ")"
                        : " (lines " + diagnosis.sourceStart() + "–" + diagnosis.sourceEnd() + ")")
                : cycle.title();
        String count = evidence.isEmpty() ? "no log evidence"
                : evidence.size() + (evidence.size() == 1 ? " occurrence" : " occurrences") + " since "
                + display.when(evidence.getFirst().loggedAt());
        return new Answer("failed", "What failed?", name, where + " · " + count, "danger", "alert-circle", "#evidence");
    }

    private static Answer proposal(RepairCycle cycle, Patch patch, List<DiffView.FileDiff> files, Author author) {
        if (patch == null) {
            String when = switch (cycle.status()) {
                case DETECTED -> "The fault is being diagnosed";
                case LOCALIZED -> "The baseline runs before any patch is requested";
                case REPAIRING -> "A patch is being requested";
                default -> "No patch was proposed";
            };
            return new Answer("proposal", "What change is proposed?", "No patch yet", when, "neutral", "file-code", "#patch");
        }
        int added = DiffView.added(files);
        int removed = DiffView.removed(files);
        String size = files.size() + (files.size() == 1 ? " file" : " files") + " · +" + added + " −" + removed;
        String detail = author.shortLabel() + ": "
                + (patch.summary() == null || patch.summary().isBlank() ? String.join(", ", patch.changedFiles()) : patch.summary())
                + " · attempt " + patch.attemptNo();
        return new Answer("proposal", "What change is proposed?", size, detail, "neutral", "file-code", "#patch");
    }

    private static Answer tests(Run patchRun, Run baseline, List<Check> checks) {
        if (patchRun == null) {
            if (baseline == null) {
                return new Answer("tests", "Did the tests pass?", "Not run yet", "The isolated validator has not run for this cycle",
                        "neutral", "info-circle", "#validation");
            }
            return baseline.passed()
                    ? new Answer("tests", "Did the tests pass?", "Baseline only", "Before any patch: " + baseline.summary(), "neutral",
                            "info-circle", "#validation")
                    : new Answer("tests", "Did the tests pass?", "Baseline failed", baseline.summary(), "danger", "x-circle", "#validation");
        }
        if (patchRun.passed()) {
            long passed = checks.stream().filter(c -> c.state().equals("pass")).count();
            return new Answer("tests", "Did the tests pass?", "Yes, all passed", passed + " of " + checks.size() + " checks · "
                    + patchRun.regression() + " · " + patchRun.catalogTest(), "success", "check-circle", "#validation");
        }
        return new Answer("tests", "Did the tests pass?", "No", patchRun.summary(), "danger", "x-circle", "#validation");
    }

    private static Answer action(RepairCycle cycle, PatchReview review, int queuePosition, ReleaseView.CycleRelease release,
                                 DeploymentControl.State deployment, List<StatusChange> history, Display display, Instant now) {
        String q = "What do you need to do?";
        if (release.unverified() != null) {
            String pause = deployment.paused() ? "Deployment is paused (by " + deployment.changedBy() + ")"
                    : "Deployment was resumed by " + deployment.changedBy();
            return new Answer("action", q, "Check the bank by hand", "Rollback not verified. " + pause + ".", "danger", "alert-circle",
                    "#release");
        }
        if (cycle.status() == CycleStatus.AWAITING_APPROVAL && review == null) {
            String effect = deployment.paused()
                    ? "approving queues it, but deployment is paused, so it waits until an operator resumes"
                    : "approving queues it for automatic deployment";
            return new Answer("action", q, "Approve or reject", (cycle.riskLevel() == null ? "This" : cycle.riskLevel().name().charAt(0)
                    + cycle.riskLevel().name().substring(1).toLowerCase() + "-risk") + " patch needs your decision; " + effect,
                    "warning", "alert-circle", "#decision");
        }
        if (review != null && review.decision() == Decision.REJECTED) {
            return new Answer("action", q, "Nothing", "Rejected by " + review.reviewedBy() + " · " + display.when(review.reviewedAt()),
                    "neutral", "x-circle", "#decision");
        }
        String last = history.isEmpty() || history.getFirst().note() == null ? "" : history.getFirst().note();
        return switch (cycle.status()) {
            case AWAITING_APPROVAL -> new Answer("action", q, "Nothing", "Approved by " + review.reviewedBy()
                    + (queuePosition > 0 ? " · Queued #" + queuePosition : " · deploying soon"), "success", "check-circle", "#decision");
            case VALIDATING -> new Answer("action", q, "Nothing", queuePosition > 0
                    ? "Low risk: queued #" + queuePosition + " to deploy without approval" : "CORAL is validating the patch",
                    "info", "activity", queuePosition > 0 ? "#release" : "#validation");
            case DETECTED, LOCALIZED, REPAIRING -> new Answer("action", q, "Nothing yet", "CORAL is "
                    + display.label(cycle.status()).toLowerCase() + " the fault", "info", "activity", "#history");
            case DEPLOYING -> new Answer("action", q, "Nothing", "CORAL is deploying the release", "info", "activity", "#release");
            case OBSERVING -> new Answer("action", q, "Nothing", release.observationEnds() == null ? "CORAL is observing the release"
                    : "Observing until " + display.when(release.observationEnds()) + " at the earliest", "info", "eye", "#release");
            case HEALED -> new Answer("action", q, "Nothing", "Healed " + display.when(cycle.updatedAt()), "success", "check-circle",
                    "#release");
            case ROLLED_BACK -> new Answer("action", q, "Nothing required", "Rolled back and verified · " + last, "neutral",
                    "rollback", "#release");
            case UNRESOLVED -> new Answer("action", q, "Fix by hand", last.isEmpty() ? "CORAL could not repair this fault" : last,
                    "danger", "x-circle", "#history");
        };
    }

    /** The validator's checks for a run, as stored in its verdict. */
    static List<Check> checks(Run run, boolean candidate, ReleaseView.CycleRelease release) {
        List<Check> checks = new ArrayList<>();
        if (run == null) {
            return checks;
        }
        boolean protectedFail = run.summary().startsWith("protected file changed");
        if (candidate) {
            checks.add(new Check("Protected files unchanged", protectedFail ? "fail" : run.summary().startsWith("patch does not apply")
                    || run.summary().startsWith("the patch changes no file") ? "skip" : "pass",
                    protectedFail ? run.summary() : "Only application source under src/main/java may change"));
        }
        String build = run.build();
        checks.add(new Check(candidate ? "Release jar and build" : "Build", switch (build) {
            case "SUCCESS" -> "pass";
            case "FAILURE" -> "fail";
            default -> "skip";
        }, switch (build) {
            case "SUCCESS" -> "Built in the isolated validator (no network)";
            case "FAILURE" -> "The build failed";
            default -> "Not run: " + run.summary();
        }));
        boolean regressionOk = REGRESSION_OK.matcher(run.regression()).matches();
        checks.add(new Check("Regression suite", !"SUCCESS".equals(build) ? "skip" : regressionOk ? "pass" : "fail",
                run.regression() + (candidate ? " · every baseline test must run and pass" : "")));
        String catalog = run.catalogTest();
        String catalogState = catalog.startsWith("not applicable") ? "skip"
                : catalog.endsWith(": passed") || catalog.contains("failed as expected") ? "pass"
                : catalog.endsWith("not run") ? "skip" : "fail";
        checks.add(new Check("Targeted test", catalogState, catalog));
        if (candidate) {
            String built = release.releases().stream()
                    .filter(r -> r.validationRunId() != null && r.validationRunId() == run.id())
                    .map(r -> r.revision() + " built before the tests · jar " + r.jarSha256().substring(0, 12) + "…")
                    .findFirst().orElse(null);
            if (run.summary().startsWith("release not verified")) {
                checks.add(new Check("Release verified", "fail", run.summary()));
            } else if (built != null) {
                checks.add(new Check("Release verified", "pass", built));
            } else if (run.passed()) {
                checks.add(new Check("Release verified", "skip", "No release record"));
            }
        }
        return checks;
    }

    /** The latest event of a kind, for templates. */
    static DeploymentEvent last(List<DeploymentEvent> events, Kind kind) {
        DeploymentEvent found = null;
        for (DeploymentEvent e : events) {
            if (e.kind() == kind) found = e;
        }
        return found;
    }
}
