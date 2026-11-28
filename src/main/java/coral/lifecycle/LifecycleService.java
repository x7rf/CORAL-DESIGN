package coral.lifecycle;

import static coral.lifecycle.CycleStatus.AWAITING_APPROVAL;
import static coral.lifecycle.CycleStatus.DEPLOYING;
import static coral.lifecycle.CycleStatus.DETECTED;
import static coral.lifecycle.CycleStatus.HEALED;
import static coral.lifecycle.CycleStatus.LOCALIZED;
import static coral.lifecycle.CycleStatus.OBSERVING;
import static coral.lifecycle.CycleStatus.REPAIRING;
import static coral.lifecycle.CycleStatus.ROLLED_BACK;
import static coral.lifecycle.CycleStatus.UNRESOLVED;
import static coral.lifecycle.CycleStatus.VALIDATING;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import coral.audit.AuditLog;
import coral.auth.OperatorRepository;
import coral.config.CoralProperties;
import coral.deployment.DeploymentControl;
import coral.lifecycle.LifecycleException.CycleNotFound;
import coral.lifecycle.LifecycleException.IllegalTransition;
import coral.lifecycle.LifecycleException.Refused;
import coral.lifecycle.LifecycleException.StaleCycle;
import coral.lifecycle.LifecycleException.TerminalCycle;
import coral.lifecycle.PatchReviewRepository.Decision;
import coral.lifecycle.PatchReviewRepository.PatchReview;
import coral.notification.AlertService;
import coral.repair.Patches;
import coral.repair.Patches.Patch;
import coral.worker.WorkKind;
import coral.worker.WorkQueue;

/**
 * The only place where a repair cycle's status changes, and the only place where the FR-21/FR-22 rules live.
 * Every change updates the cycle, writes its status_change audit record and queues the next job
 * in one database transaction, so either all of it is saved or none of it is.
 */
@Service
public class LifecycleService {

    public static final String SYSTEM = "system";
    private static final Logger log = LoggerFactory.getLogger(LifecycleService.class);
    static final int MAX_REASON_LENGTH = 500;
    private static final EnumSet<CycleStatus> REPAIR_STAGES = EnumSet.of(DETECTED, LOCALIZED, REPAIRING, VALIDATING);

    private final RepairCycleRepository cycles;
    private final PatchReviewRepository reviews;
    private final Patches patches;
    private final WorkQueue work;
    private final DeploymentControl deployment;
    private final AuditLog audit;
    private final OperatorRepository operators;
    private final CoralProperties properties;
    private final AlertService alerts;
    private final Clock clock;

    public LifecycleService(RepairCycleRepository cycles, PatchReviewRepository reviews, Patches patches, WorkQueue work,
                            DeploymentControl deployment, AuditLog audit, OperatorRepository operators,
                            CoralProperties properties, AlertService alerts, Clock clock) {
        this.cycles = cycles;
        this.reviews = reviews;
        this.patches = patches;
        this.work = work;
        this.deployment = deployment;
        this.audit = audit;
        this.operators = operators;
        this.properties = properties;
        this.alerts = alerts;
        this.clock = clock;
    }

    /**
     * FR-22. A change is legal only if it is:
     * the next status in FR-21 order (a Low-risk patch skips Awaiting Approval and a Medium/High one never does),
     * Validating back to Repairing, Deploying or Observing to Rolled Back, or any non-final status to Unresolved.
     */
    public static boolean isAllowed(CycleStatus from, CycleStatus to, RiskLevel risk) {
        if (from == null || to == null || from == to || from.isFinal()) {
            return false;
        }
        if (to == UNRESOLVED) {
            return true;
        }
        return switch (from) {
            case DETECTED -> to == LOCALIZED;
            case LOCALIZED -> to == REPAIRING;
            case REPAIRING -> to == VALIDATING;
            case VALIDATING -> to == REPAIRING
                    || (to == AWAITING_APPROVAL && risk != null && risk.needsApproval())
                    || (to == DEPLOYING && risk == RiskLevel.LOW);
            case AWAITING_APPROVAL -> to == DEPLOYING;
            case DEPLOYING -> to == OBSERVING || to == ROLLED_BACK;
            case OBSERVING -> to == HEALED || to == ROLLED_BACK;
            default -> false;
        };
    }

    /** The result of {@link #openOrJoin}: the cycle, and whether this call opened it. */
    public record Opening(RepairCycle cycle, boolean opened) {
    }

    /** FR-04: opens a Detected cycle, or returns the unfinished cycle that already has this problem and message. */
    @Transactional
    public RepairCycle open(String problemType, String title, String errorMessage) {
        return openOrJoin(problemType, title, errorMessage, "Evidence matched " + problemType).cycle();
    }

    /**
     * FR-04 and D-09: returns the unfinished cycle with the same problem type and error message (digits masked),
     * or opens a new Detected cycle as {@code system} with the given note and queues its first job.
     * A cycle in a final status never matches, so a repeat after it ends opens a new cycle.
     */
    @Transactional
    public Opening openOrJoin(String problemType, String title, String errorMessage, String note) {
        String key = dedupKey(problemType, errorMessage);
        Optional<RepairCycle> existing = cycles.findUnfinishedByDedupKey(key);
        if (existing.isPresent()) {
            return new Opening(existing.get(), false);
        }
        Instant now = clock.instant();
        long id = cycles.insert(problemType, title, errorMessage, key, now);
        cycles.insertStatusChange(id, null, DETECTED, SYSTEM, now, note);
        work.enqueue(id, WorkKind.ANALYZE);
        return new Opening(get(id), true);
    }

    /** General status change. {@code expected} guards against acting on an out-of-date view (null skips the check). */
    @Transactional
    public RepairCycle transition(long cycleId, CycleStatus expected, CycleStatus next, String actor, String note) {
        return apply(get(cycleId), expected, next, actor, note);
    }

    /** FR-11 and FR-12: a failed attempt goes back to Repairing, or ends the cycle at the attempt limit. */
    @Transactional
    public RepairCycle recordFailedAttempt(long cycleId, String reason) {
        RepairCycle cycle = get(cycleId);
        requireNotFinal(cycle);
        if (!REPAIR_STAGES.contains(cycle.status())) {
            throw new Refused("Failed attempts only count while a cycle is being repaired; cycle #" + cycleId + " is " + cycle.status());
        }
        if (!cycles.incrementFailedAttempts(cycle, clock.instant())) {
            throw stale(cycle);
        }
        RepairCycle counted = get(cycleId);
        int attempts = counted.failedAttempts();
        int limit = properties.attemptLimit();
        audit.record(cycleId, SYSTEM, "ATTEMPT_FAILED", "Failed attempt " + attempts + " of " + limit + ": " + reason);
        if (attempts >= limit) {
            return apply(counted, null, UNRESOLVED, SYSTEM, "Attempt limit reached (" + attempts + " of " + limit + "): " + reason);
        }
        if (counted.status() == VALIDATING) {
            return apply(counted, null, REPAIRING, SYSTEM, "Attempt " + attempts + " failed: " + reason);
        }
        work.enqueue(cycleId, WorkKind.forStatus(counted.status()));
        return counted;
    }

    /** {@link #acceptValidatedPatch(long, long, RiskPolicy.Assessment)} with a plain reason. */
    @Transactional
    public RepairCycle acceptValidatedPatch(long cycleId, long patchId, RiskLevel risk) {
        return acceptValidatedPatch(cycleId, patchId, new RiskPolicy.Assessment(risk, "Risk " + risk));
    }

    /**
     * A patch passed validation and was classified (FR-13). Medium and High risk wait for an operator; Low risk joins
     * the deployment queue and keeps the Validating status until its deployment starts (D-05). The risk reason is
     * saved with the patch.
     */
    @Transactional
    public RepairCycle acceptValidatedPatch(long cycleId, long patchId, RiskPolicy.Assessment risk) {
        RepairCycle cycle = get(cycleId);
        requireStatus(cycle, VALIDATING);
        Patch patch = latestPatch(cycle);
        if (patch.id() != patchId) {
            throw new Refused("Patch " + patchId + " is not the latest attempt for cycle #" + cycleId);
        }
        if (!cycles.updateRisk(cycle, risk.level(), clock.instant())) {
            throw stale(cycle);
        }
        patches.recordEvent(patchId, "ACCEPTED", risk.reason());
        RepairCycle classified = get(cycleId);
        if (risk.level().needsApproval()) {
            return apply(classified, VALIDATING, AWAITING_APPROVAL, SYSTEM, risk.reason() + ". Operator approval required");
        }
        work.enqueue(cycleId, WorkKind.DEPLOY);
        audit.record(cycleId, SYSTEM, "DEPLOYMENT_QUEUED", "Low-risk patch attempt " + patch.attemptNo()
                + " is eligible without approval (" + risk.reason() + ")");
        return classified;
    }

    /** What an approve or reject request did. A repeated click finds the decision already recorded. */
    public record ReviewOutcome(boolean recorded, PatchReview review) {
    }

    /** FR-14 approve for the cycle's latest patch. Prefer {@link #approve(long, long, String)}, which names the patch. */
    @Transactional
    public ReviewOutcome approve(long cycleId, String username) {
        RepairCycle cycle = get(cycleId);
        requireNotFinal(cycle);
        return approve(cycleId, latestPatch(cycle).id(), username);
    }

    /**
     * FR-14 approve, bound to the patch the operator reviewed. Queues the deployment; the status stays Awaiting
     * Approval until it starts (D-05). Approving a patch that is already approved changes nothing, so a double click
     * is safe; a page showing an older patch, or a cycle that moved on, is refused.
     */
    @Transactional
    public ReviewOutcome approve(long cycleId, long patchId, String username) {
        requireOperator(username);
        RepairCycle cycle = get(cycleId);
        Optional<PatchReview> earlier = reviews.forPatch(patchId).filter(r -> r.cycleId() == cycleId);
        if (earlier.isPresent() && earlier.get().decision() == Decision.APPROVED) {
            return new ReviewOutcome(false, earlier.get());
        }
        requireStatus(cycle, AWAITING_APPROVAL);
        Patch patch = reviewedPatch(cycle, patchId);
        requireUndecided(patch);
        reviews.insert(cycleId, patch.id(), Decision.APPROVED, null, username, clock.instant());
        work.enqueue(cycleId, WorkKind.DEPLOY);
        audit.record(cycleId, username, "PATCH_APPROVED", "Patch attempt " + patch.attemptNo() + " (patch " + patch.id()
                + ") queued for deployment");
        return new ReviewOutcome(true, reviews.forPatch(patch.id()).orElseThrow());
    }

    /** FR-14 reject for the cycle's latest patch. Prefer {@link #reject(long, long, String, String)}. */
    @Transactional
    public RepairCycle reject(long cycleId, String username, String reason) {
        RepairCycle cycle = get(cycleId);
        requireNotFinal(cycle);
        reject(cycleId, latestPatch(cycle).id(), username, reason);
        return get(cycleId);
    }

    /**
     * FR-14 reject, bound to the patch the operator reviewed: records the decision with its required reason and marks
     * the cycle Unresolved under the operator's username. A repeated click finds the rejection already recorded.
     */
    @Transactional
    public ReviewOutcome reject(long cycleId, long patchId, String username, String reason) {
        requireOperator(username);
        String text = reason == null ? "" : reason.trim();
        RepairCycle cycle = get(cycleId);
        Optional<PatchReview> earlier = reviews.forPatch(patchId).filter(r -> r.cycleId() == cycleId);
        if (earlier.isPresent() && earlier.get().decision() == Decision.REJECTED) {
            return new ReviewOutcome(false, earlier.get());
        }
        if (text.isEmpty()) {
            throw new Refused("A reason is required to reject a patch");
        }
        if (text.length() > MAX_REASON_LENGTH) {
            throw new Refused("The reason must be at most " + MAX_REASON_LENGTH + " characters");
        }
        requireStatus(cycle, AWAITING_APPROVAL);
        Patch patch = reviewedPatch(cycle, patchId);
        requireUndecided(patch);
        reviews.insert(cycleId, patch.id(), Decision.REJECTED, text, username, clock.instant());
        apply(cycle, AWAITING_APPROVAL, UNRESOLVED, username, "Rejected: " + text);
        return new ReviewOutcome(true, reviews.forPatch(patch.id()).orElseThrow());
    }

    /** The approval that lets this cycle's patch deploy, if any (D-03 carries it to a re-validated release). */
    public Optional<PatchReview> approvalFor(long cycleId) {
        return patches.latestFor(cycleId).flatMap(p -> reviews.forPatch(p.id())).filter(r -> r.decision() == Decision.APPROVED);
    }

    /** Starts a queued deployment. An approved patch's change is recorded under the approving operator (D-06). */
    @Transactional
    public RepairCycle startDeployment(long cycleId) {
        RepairCycle cycle = get(cycleId);
        String actor = cycle.status() == AWAITING_APPROVAL ? approvalOf(cycle).reviewedBy() : SYSTEM;
        return apply(cycle, null, DEPLOYING, actor, "Deployment started");
    }

    public RepairCycle get(long cycleId) {
        return cycles.find(cycleId).orElseThrow(() -> new CycleNotFound(cycleId));
    }

    static String dedupKey(String problemType, String errorMessage) {
        return problemType + "|" + errorMessage.trim().replaceAll("\\d+", "#");
    }

    private RepairCycle apply(RepairCycle cycle, CycleStatus expected, CycleStatus next, String actor, String note) {
        requireActor(actor);
        if (expected != null && cycle.status() != expected) {
            requireNotFinal(cycle);
            throw new StaleCycle(cycle.id(), expected, cycle.status());
        }
        requireNotFinal(cycle);
        if (!isAllowed(cycle.status(), next, cycle.riskLevel())) {
            throw refused(new IllegalTransition(cycle.status(), next, cycle.riskLevel()));
        }
        checkPreconditions(cycle, next);
        Instant now = clock.instant();
        if (!cycles.updateStatus(cycle, next, now)) {
            throw stale(cycle);
        }
        long change = cycles.insertStatusChange(cycle.id(), cycle.status(), next, actor, now, note);
        alerts.statusChanged(cycle, change, next, note);
        WorkKind job = WorkKind.forStatus(next);
        if (job != null) {
            work.enqueue(cycle.id(), job);
        } else {
            work.cancelPending(cycle.id());
        }
        return get(cycle.id());
    }

    /** Business preconditions that go with a legal change. */
    private void checkPreconditions(RepairCycle cycle, CycleStatus next) {
        if (next == AWAITING_APPROVAL || (next == DEPLOYING && cycle.status() == VALIDATING)) {
            latestPatch(cycle);
        }
        if (next == DEPLOYING) {
            if (cycle.status() == AWAITING_APPROVAL) {
                approvalOf(cycle);
            }
            if (deployment.isPaused()) {
                throw new Refused("Automatic deployment is paused; the patch stays in the queue");
            }
            if (cycles.deploymentInProgress()) {
                throw new Refused("Another patch is being deployed or observed; the patch stays in the queue");
            }
        }
    }

    private Patch latestPatch(RepairCycle cycle) {
        return patches.latestFor(cycle.id()).orElseThrow(() -> new Refused("Cycle #" + cycle.id() + " has no patch yet"));
    }

    /** The patch the operator reviewed, which must still be the cycle's latest attempt. */
    private Patch reviewedPatch(RepairCycle cycle, long patchId) {
        Patch latest = latestPatch(cycle);
        if (latest.id() != patchId) {
            throw new Refused("The page showed an older patch (" + patchId + "); cycle #" + cycle.id()
                    + " now has attempt " + latest.attemptNo() + ". Reload the page and review it.");
        }
        return latest;
    }

    private PatchReview approvalOf(RepairCycle cycle) {
        return reviews.forPatch(latestPatch(cycle).id())
                .filter(r -> r.decision() == Decision.APPROVED)
                .orElseThrow(() -> new Refused("Cycle #" + cycle.id() + " has not been approved"));
    }

    private void requireUndecided(Patch patch) {
        reviews.forPatch(patch.id()).ifPresent(r -> {
            throw new Refused("This patch was already " + r.decision().name().toLowerCase() + " by " + r.reviewedBy());
        });
    }

    private void requireStatus(RepairCycle cycle, CycleStatus status) {
        requireNotFinal(cycle);
        if (cycle.status() != status) {
            throw new StaleCycle(cycle.id(), status, cycle.status());
        }
    }

    private static void requireNotFinal(RepairCycle cycle) {
        if (cycle.status().isFinal()) {
            throw refused(new TerminalCycle(cycle.id(), cycle.status()));
        }
    }

    /** FR-22: a refused change is logged; the status and history stay as they were. */
    private static <E extends LifecycleException> E refused(E e) {
        log.warn("Refused status change: {}", e.getMessage());
        return e;
    }

    private void requireActor(String actor) {
        if (!SYSTEM.equals(actor)) {
            requireOperator(actor);
        }
    }

    private void requireOperator(String username) {
        if (username == null || !operators.exists(username)) {
            throw new Refused("Unknown operator '" + username + "'");
        }
    }

    private StaleCycle stale(RepairCycle cycle) {
        return new StaleCycle(cycle.id(), cycle.status(), get(cycle.id()).status());
    }
}
